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
import com.lightningpom.core.identity.UserAccount;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.port.SessionRegistry;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.PlatformAdminGuard;
import com.lightningpom.core.security.PlatformAdminStore;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import java.time.Instant;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

/**
 * Stops and restarts a person's ability to sign in — the last thing an operator could decide but not do.
 *
 * <p>{@code UserAccount.Status.DISABLED} has been enforced since this delivery's first login endpoint:
 * {@code LocalAuthentication} refuses a non-active account, and the person cannot even rotate
 * their own password back. What never existed was a route that could put that value on an account, so the state
 * was a rule with no tool: the only way to stop somebody was to delete rows by hand, which is the shape of an
 * incident report rather than an operation.
 *
 * <p><b>One invariant carries this slice, restated for a different verb.</b> A tenant
 * must never end up with nobody active who can manage membership. Removing the last
 * OWNER's role for exactly this reason; suspending that same person reaches the same state through a different
 * door — the rows stay, the roles stay, and nobody can log in to undo it. So this refuses to suspend an account
 * that is the last <em>active</em> owner of <em>any</em> tenant it belongs to. Any tenant, not just the
 * caller's: status is a global column, so an operator standing in tenant A can reach an account that also owns
 * tenant B, and a guard that only looked at A would leave B ownerless while reading as if it had checked.
 *
 * <p><b>The invariant is enforced by the write, not by a read, and that is the whole design of this class.</b>
 * It used to be a read: count the active owners, refuse if this was the last one, re-read the count after the
 * audit append on the theory that the tenant's chain head is the delivery's serialization point. Within one
 * tenant that measured safe (one refusal in 8 of 8 rounds); across tenants it measured broken — 8 rounds out of
 * 8 stranded a third tenant, and the attempted fix of appending to every affected chain head did not help
 * either. The reason turned out to be the engine rather than the ordering: under MySQL's default REPEATABLE
 * READ a transaction's snapshot is fixed by its first plain read, which in this delivery is a {@code SELECT}
 * inside the audit append, and <em>nothing that happens later — including waiting for a lock across somebody
 * else's commit — refreshes it</em>. {@code SnapshotOrderProbeTest} measures that directly. So this class does
 * not try to know the answer any more: {@link UserStore#suspendUnlessLastActiveOwner} states the condition in
 * the write's own {@code WHERE}, the engine evaluates it against current values, and
 * <b>zero rows affected is the refusal</b>. That is also why nothing here reads owners any more — a
 * pre-check could only be a guess, and a guess that occasionally refuses a legitimate suspension is worse than
 * no guess, because the message and the mechanism would disagree about what is safe.
 *
 * <p>Because the write is the guard, the audit event is appended <em>after</em> it rather than before, which is
 * the reverse of every other use case that appends first to acquire the tenant's chain head.
 * Here the append has no serialising work left to do, and putting it second means a refusal writes nothing at
 * any layer — no event, no sequence number — instead of relying on the transaction to take back what was
 * already appended.
 *
 * <p>The refusal does not name the tenant it is protecting. The caller is allowed to know that their request
 * would strand a tenant; they are not, by this route, handed a list of which tenants the target belongs to —
 * {@code membershipsOf} is documented as the one tenant list nobody but the person themselves is ever shown,
 * and a safety check is not a reason to widen that. The same discipline covers the reach
 * refusal, and the condition written into the SQL keeps that promise by reporting no tenant either.
 *
 * <p><b>What a status write does not touch.</b> Not the credential, not the rotation flag, not the roles.
 * Reinstating a person who never replaced an administrator-chosen password finds the gate exactly where they
 * left it — lifting it here would turn "come back" into "come back using the password your administrator
 * typed", which is the state this guard exists to prevent.
 *
 * <p><b>Suspension now ends the sessions it affects.</b> The same transaction deletes every
 * session row the account holds, in every tenant, and the next request carrying one of them is refused. The
 * guarantee is "from the next request": a request that already passed the session check keeps the identity it
 * started with. Reinstatement ends nothing, because it only adds a way back in.
 *
 * <p><b>A status that already says what you are asking is refused rather than reported as success.</b> Same
 * reasoning as refusing to revoke a role the person does not hold: a silent no-op tells the operator
 * the account is now suspended when it was already suspended by somebody else, and the one fact worth knowing —
 * who did this, when — is then nowhere. This one is checked by reading the account, and that is a legitimate
 * read rather than a guard: being wrong about it in a race costs an extra refusal message, not a stranded
 * tenant, so it does not have to be airtight to be worth having.
 *
 * <p><b>Disabling yourself is allowed, and is not a hole.</b> A person with peers left in every tenant they own
 * can retire their own account, and the invariant above is exactly what makes that survivable: it cannot be the
 * last active owner anywhere. Refusing the act itself would be friction with no adversary behind it — the same
 * reasoning used to skip forcing the bootstrap operator to rotate a password they had just typed.
 *
 * <p>Two audit action names rather than one with a detail field, because the question an auditor types into a
 * search is "who did I suspend", and a chain where that answer needs to be parsed out of free text is a chain
 * nobody reads. The record lands in the caller's tenant's chain — the same global-state-on-a-per-tenant-chain
 * limitation named for passwords, and it applies here too: accounts are global, chains are not.
 */
public final class SetAccountStatusUseCase {

    public static final String DISABLE_ACTION = "identity.user.disable";
    public static final String ENABLE_ACTION = "identity.user.enable";

    /**
     * Reported when the write refused. Deliberately does not say which tenant, and why, in the class note above.
     */
    static final String LAST_ACTIVE_OWNER = "this account is the last active owner of a tenant it belongs to;"
            + " suspending it would leave nobody who can put it back";

    private final UserStore users;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;
    private final SessionRegistry sessions;
    private final PlatformAdminStore admins;

    public SetAccountStatusUseCase(
            UserStore users,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            SessionRegistry sessions,
            PlatformAdminStore admins) {
        this.users = Objects.requireNonNull(users, "users");
        this.audit = Objects.requireNonNull(audit, "audit");
        this.unitOfWork = Objects.requireNonNull(unitOfWork, "unitOfWork");
        this.sessions = Objects.requireNonNull(sessions, "sessions");
        this.admins = Objects.requireNonNull(admins, "admins");
    }

    public void disable(Principal caller, String userId, Instant now) {
        set(caller, userId, UserAccount.Status.DISABLED, now);
    }

    public void enable(Principal caller, String userId, Instant now) {
        set(caller, userId, UserAccount.Status.ACTIVE, now);
    }

    private void set(Principal caller, String userId, UserAccount.Status wanted, Instant now) {
        TenantId tenant = caller.tenant();
        RoleBasedAuthorizer.require(caller, Action.MANAGE_USER_STATUS, tenant);

        UUID person = Uuids.user(userId);
        RoleBasedAuthorizer.requireRow(
                caller, Action.MANAGE_USER_STATUS, ResourceType.MEMBERSHIP, tenant, person, person.toString());
        if (users.rolesOf(person, tenant).isEmpty()) {
            throw new IllegalArgumentException(UserStore.NOT_IN_THIS_TENANT);
        }
        PlatformAdminGuard.requireTenantReach(person, caller, admins);
        UserAccount account =
                users.findById(person).orElseThrow(() -> new IllegalArgumentException(UserStore.NOT_IN_THIS_TENANT));
        if (account.status() == wanted) {
            throw new IllegalArgumentException(
                    "this account is already " + wanted.name().toLowerCase(Locale.ROOT)
                            + "; a request that changes nothing is not reported as a change");
        }

        String action = wanted == UserAccount.Status.DISABLED ? DISABLE_ACTION : ENABLE_ACTION;
        unitOfWork.run(() -> {
            // The write first, and only then the event. Not a style choice: in every other use case here the
            // append comes first because the chain head is what serialises the decision, and here it no longer
            // is — the suspend statement carries its own condition and is the serialising step. Keeping the
            // old order would still be correct against a real database (the refusal rolls the event back with
            // the transaction), but it would make "a refusal records nothing" a claim that only holds if you
            // know there is a transaction underneath, which is exactly the kind of invariant that reads true
            // in the javadoc and false in the next test double.
            int ended;
            if (wanted == UserAccount.Status.DISABLED) {
                if (users.suspendUnlessLastActiveOwner(person, now) == 0) {
                    throw new IllegalArgumentException(LAST_ACTIVE_OWNER);
                }
                // Status is global, so this is the one eviction that spans every tenant the account can stand
                // in. A suspension that left a session alive would let the person keep working exactly as the
                // operator who stopped them intended they could not.
                ended = sessions.revokeAll(person);
            } else {
                users.reinstate(person, now);
                ended = 0;
            }
            audit.append(AuditEvent.of(
                    tenant,
                    caller.id(),
                    action,
                    AuditTargets.USER + person,
                    AuditDetails.of(
                            "from",
                            account.status().name(),
                            "to",
                            wanted.name(),
                            "signedOut",
                            ended > 0,
                            "count",
                            ended,
                            "passwordRotation",
                            wanted == UserAccount.Status.DISABLED ? "unchanged" : "owed"),
                    now));
            return null;
        });
    }
}
