/*
 * Copyright 2026 LightningPom contributors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.lightningpom.identity.core.usecase;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.Uuids;
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.port.SessionRegistry;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Takes roles away from a person in the tenant the caller stands in.
 *
 * <p>The counterpart to {@code GrantMembershipUseCase}, which said plainly that it could only add. Adding and
 * removing sit behind the same action because they are the same judgement — "you may decide who holds what
 * here" — and a separate permission would let a deployment grant one and forget the other.
 *
 * <p><b>One invariant is worth more than the permission check: a tenant never ends up with zero owners.</b>
 * Ownership is the only role that can manage membership, so the last owner removing their own role does not
 * leave a smaller tenant — it leaves a tenant nobody can add anyone to, including themselves, with no
 * recovery path in the product. That is a door that locks from the outside, and the refusal has to come from
 * this use case rather from a UI that might or might not exist. It is refused as a bad request rather than a
 * permission failure because the caller <em>is</em> allowed to do this — it is the state that will not accept
 * it.
 *
 * <p><b>The guard lives in the delete, not in a count taken before it.</b> It used to be a count: read how many
 * owners the tenant has, refuse if this is the last one, and re-read the count after the audit append on the
 * theory that the tenant's chain head is the delivery's serialization point so the second revoker would see the
 * first one's commit. That measured safe — {@code TenantMembershipOnMysqlTest} still runs the eight-round race
 * that first caught the interleaving, and it still refuses exactly one writer — but the reason it measured safe
 * turned out not to be the ordering: removing a condition from an equivalent statement broke the same-tenant
 * case, which showed the count had simply been reading a fresh snapshot. A tenant that
 * loses its last owner cannot add one back, least of all to whoever did it, so the guarantee is now inside
 * {@link UserStore#removeRolesUnlessLastOwner}: the engine decides against current values, and zero rows deleted
 * is the refusal. The count the old check used is gone from the port — see the note on
 * {@link UserStore#removeRolesUnlessLastOwner} about why an API shaped like a gate is not kept around.
 *
 * <p>Removing roles the person does not hold is refused. A typo in a revoke is not harmless: the caller would
 * be told "done" while the person they meant to reduce keeps everything, and silence is how a permission that
 * was supposed to be gone stays.
 *
 * <p><b>What happens to a session that already exists.</b> The same transaction that removes
 * the roles deletes this person's session rows in this tenant, so the next request carrying one of those
 * sessions is refused and the browser has to sign in again with the reduced roles. The guarantee is still
 * "from the next request", not "the request already in flight is interrupted" - a request that passed the
 * session check before this commit finishes with the roles it started with. Sessions in other tenants are
 * untouched: their {@code Principal} never contained this tenant's roles.
 */
public final class RevokeMembershipUseCase {

    public static final String ACTION = "identity.membership.revoke";

    private final UserStore users;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;
    private final SessionRegistry sessions;

    public RevokeMembershipUseCase(
            UserStore users, AuditRecorder audit, UnitOfWork unitOfWork, SessionRegistry sessions) {
        this.users = users;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
        this.sessions = sessions;
    }

    public void revoke(Principal caller, String userId, Set<Role> roles, Instant now) {
        TenantId tenant = caller.tenant();
        RoleBasedAuthorizer.require(caller, Action.MANAGE_MEMBERSHIP, tenant);
        UUID scoped = Uuids.user(userId);
        RoleBasedAuthorizer.requireRow(
                caller, Action.MANAGE_MEMBERSHIP, ResourceType.MEMBERSHIP, tenant, scoped, scoped.toString());
        if (roles == null || roles.isEmpty()) {
            throw new IllegalArgumentException("revoking no role would report a change that did not happen");
        }

        UUID person = Uuids.user(userId);
        Set<Role> held = users.rolesOf(person, tenant);
        if (roles.stream().noneMatch(held::contains)) {
            throw new IllegalArgumentException("this member holds none of the roles named: " + List.copyOf(roles));
        }

        // No count here, and no early refusal built from one: the guard is in the delete below. A check up
        // here used to fire first, which made every probe above the store pass while the statement's own
        // condition was removed — the adapter looked untested because the use case had already answered.
        //
        // Computed rather than re-read after the delete: the answer is already known from the roles held and
        // the roles named, and reading the store again inside the transaction would make the event's own
        // detail depend on where in the transaction the read happened.
        List<String> stillHolds = held.stream()
                .filter(role -> !roles.contains(role))
                .map(Enum::name)
                .sorted()
                .toList();

        unitOfWork.run(() -> {
            // The delete first and the event second, and both halves of that order matter. The statement
            // carries the last-owner condition, so its row count is the only answer that can be trusted;
            // appending afterwards means a refusal has written nothing at any layer — no event, no sequence
            // number — rather than depending on a transaction to take back what was already appended.
            //
            // Zero rows can only mean the guard held. A revoke naming roles the person does not hold was
            // refused above, so there was at least one row here to remove.
            if (users.removeRolesUnlessLastOwner(person, tenant, roles, now) == 0) {
                throw new IllegalArgumentException(
                        "this is the tenant's last owner; removing it would leave " + "nobody who can add one back");
            }
            users.bumpPermissionVersion(tenant, person);
            int ended = sessions.revokeInTenant(person, tenant);
            audit.append(AuditEvent.of(
                    tenant,
                    caller.id(),
                    ACTION,
                    AuditTargets.USER + person,
                    AuditDetails.of(
                            "removed",
                            roles.stream().map(Enum::name).sorted().toList(),
                            "still_holds",
                            stillHolds,
                            "signedOut",
                            true,
                            "count",
                            ended),
                    now));
            return null;
        });
    }
}
