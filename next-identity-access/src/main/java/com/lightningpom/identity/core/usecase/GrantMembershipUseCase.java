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

import com.lightningpom.core.Uuids;
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.identity.UserAccount;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.port.SessionRegistry;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.core.security.RolePolicy;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Adds a person to the tenant the caller is standing in.
 *
 * <p>The resource tenant is the caller's own, never an argument. That is what stops this from becoming a way to
 * hand someone the keys of a tenant the actor cannot even see: {@code RoleBasedAuthorizer.require} refuses a
 * caller whose tenant differs from the resource tenant, so "add people where you are an owner today" is one
 * check rather than a second rule written by whoever gets here first.
 *
 * <p>Roles are added, not replaced — see {@code UserStore.addMembership}. A request that reads like a
 * replacement ("make Alice just an observer") is two calls here and in {@code RevokeMembershipUseCase}, and
 * implementing it as one write would hide which roles went away. Keeping the two directions apart is also
 * what lets each of them state its own invariant: this one cannot shrink a membership, that one cannot
 * empty a tenant of owners.
 *
 * <p>The event is chained even though it adds nothing to the caller's own power: a role handed to a second
 * person changes who is able to act on this tenant's machines afterwards, which is exactly the kind of fact an
 * audit reader is entitled to find in order.
 *
 * <p>The grant also ends the person's sessions in this tenant. A session carries the roles
 * it was opened with, so a grant that left it alone would not take effect until the person signed in again -
 * the same delay the revoke side has always had. Both directions now say what they mean: after this call, the
 * next login builds the new role set, and the old session cannot be used in the meantime.
 */
public final class GrantMembershipUseCase {

    public static final String ACTION = "identity.membership.grant";

    private final UserStore users;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;
    private final SessionRegistry sessions;

    public GrantMembershipUseCase(
            UserStore users, AuditRecorder audit, UnitOfWork unitOfWork, SessionRegistry sessions) {
        this.users = users;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
        this.sessions = sessions;
    }

    /**
     * Adds the person named by exactly one of {@code userId} or {@code loginName} to the caller's tenant.
     *
     * <p>The login-name route exists because a user id is otherwise only obtainable from a roster the caller's
     * tenant does not contain: an account that has never held a role here is invisible to every read this
     * delivery allows, and re-creating it fails on the globally unique login name. Resolving the name here is
     * the smallest answer; a cross-tenant account list would be a platform-wide read this delivery does not
     * have a role for.
     *
     * <p>It has a price, and it is paid knowingly: an owner can now ask "is this login known here" and get a
     * yes or no, which is one bit about an account outside their tenant. The alternative was telling operators
     * to fetch the id from the person they want to add. The answer names no other tenant, no id until the grant
     * succeeds, and never reveals which tenant the account is in.
     */
    public void grant(Principal caller, String userId, String loginName, Set<Role> roles, Instant now) {
        RoleBasedAuthorizer.require(caller, Action.MANAGE_MEMBERSHIP, caller.tenant());

        if (roles == null || roles.isEmpty()) {
            throw new AuthorizationException("a membership is a set of roles; granting none would say nothing");
        }
        UUID person = resolve(userId, loginName);
        RoleBasedAuthorizer.requireRow(
                caller, Action.MANAGE_MEMBERSHIP, ResourceType.MEMBERSHIP, caller.tenant(), person, person.toString());
        RolePolicy.requireLegacyRolesSubset(caller, roles);

        List<String> granted = roles.stream().map(Enum::name).sorted().toList();
        unitOfWork.run(() -> {
            audit.append(AuditEvent.of(
                    caller.tenant(),
                    caller.id(),
                    ACTION,
                    AuditTargets.USER + person,
                    AuditDetails.of("roles", granted, "signedOut", true),
                    now));
            users.addMembership(person, caller.tenant(), roles, now);
            // The snapshot cache is versioned on the same row the marker lives on: same transaction, so a
            // request never reads the new membership against the old version.
            users.bumpPermissionVersion(caller.tenant(), person);
            // A grant is a role change too. Leaving the old Principal alive would make "you are now an
            // operator" true only at the next login, which is the stale-snapshot behaviour this slice exists
            // to remove; ending the session is the one mechanism that covers both directions of a role change.
            sessions.revokeInTenant(person, caller.tenant());
            return null;
        });
    }

    private UUID resolve(String userId, String loginName) {
        boolean byId = userId != null && !userId.isBlank();
        boolean byLogin = loginName != null && !loginName.isBlank();
        if (byId == byLogin) {
            throw new IllegalArgumentException("name exactly one of userId or loginName");
        }
        if (byId) {
            UUID person = Uuids.user(userId);
            if (users.findById(person).isEmpty()) {
                // Deliberately not "no such user" with an id echoed to a tenant that cannot see them: accounts
                // are global and this API has never confirmed the existence of one outside its home tenant.
                throw new IllegalArgumentException("no account with that id is known to this deployment");
            }
            return person;
        }
        return users.findByLogin(loginName)
                .map(UserAccount::id)
                .orElseThrow(() ->
                        new IllegalArgumentException("no account with that login name is known to this deployment"));
    }
}
