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
import com.lightningpom.core.security.PasswordHasher;
import com.lightningpom.core.security.PlatformAdminGuard;
import com.lightningpom.core.security.PlatformAdminStore;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.identity.core.identity.AccountPolicy;
import java.time.Instant;
import java.util.Arrays;
import java.util.Objects;
import java.util.UUID;

/**
 * Lets an administrator put a working password back on somebody else's account.
 *
 * <p>This route is necessary rather than merely convenient: an
 * administrator can create a person and can force that person to replace the password they were given, but
 * nothing in the delivery could help the person who then forgets the replacement. The only way out was to
 * create a second account, which leaves the first one holding an agent's audit trail and nobody able to log
 * into it. Every product that ever shipped an "unlock account" button shipped it because of that shape.
 *
 * <p><b>The reset does not clear the change-requirement — it sets it.</b> This is the one difference between
 * this and the route a person uses on themselves, and it is the whole reason the change-requirement survives being
 * rescued: a reset that produced a settled credential would hand the account a secret a third party knows and
 * mark it as no longer needing anything. The person being rescued therefore arrives at the same door they
 * arrived at when they were created: sign in with what the administrator typed, replace it, then work.
 *
 * <p><b>Whose account may be named.</b> Accounts are global and the credential is a global column, so this is
 * not a tenant-scoped power; what is tenant-scoped is the reach. The named id has to hold a role in the tenant
 * the caller is standing in, which is the same bound the roster uses to decide who it shows. The refusal for
 * "no such account" and "not one of yours" is deliberately one message: the delivery already refuses to answer
 * "does this id exist, if the person asking cannot see them" anywhere else, and an administrative write whose
 * error text differs by that question would answer it anyway.
 *
 * <p><b>Why an owner may not name themselves.</b> A self-reset through this door would be a downgrade of the
 * other one: it requires no current password, and it puts the caller straight back behind the rotation gate
 * with nobody to unlock them. {@code ChangePasswordUseCase} is the route that proves the secret you already
 * have, and it stays the only way to change your own.
 *
 * <p><b>What this does not touch.</b> Not the roles, not the tenant, not the account's status — a reset leaves
 * a disabled account disabled, which is the right answer rather than a gap: this route moves a credential, and
 * lifting somebody else's suspension is a different decision with its own name (it is the next thing on the
 * list, and it needs the same reach check).
 *
 * <p><b>Every session of the target ends.</b> The reset deletes every session row the
 * account holds, in every tenant, in the same transaction. A reset hands out a secret a third party knows and
 * then marks the account as still owing a rotation; leaving any old browser alive would let the person kept
 * signed in as the account the operator just took over. This is the same shape
 * {@code ResetMemberMfaUseCase} uses for a global second factor, and the same note applies: the guarantee is
 * "from the next request", not "the in-flight request is interrupted".
 *
 * <p>Where the record goes: the account is global, the audit chain is not, so the event lands in the chain of
 * the tenant the caller was standing in. Same limitation named for a self-change, and the reason
 * this is a separate action name rather than {@code identity.password.change}: an operator reading the chain
 * has to be able to tell "they changed it" from "I changed it for them".
 */
public final class ResetMemberPasswordUseCase {

    public static final String ACTION = "identity.password.reset";

    private final UserStore users;
    private final PasswordHasher hasher;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;
    private final SessionRegistry sessions;
    private final PlatformAdminStore admins;

    public ResetMemberPasswordUseCase(
            UserStore users,
            PasswordHasher hasher,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            SessionRegistry sessions,
            PlatformAdminStore admins) {
        this.users = Objects.requireNonNull(users, "users");
        this.hasher = Objects.requireNonNull(hasher, "hasher");
        this.audit = Objects.requireNonNull(audit, "audit");
        this.unitOfWork = Objects.requireNonNull(unitOfWork, "unitOfWork");
        this.sessions = Objects.requireNonNull(sessions, "sessions");
        this.admins = Objects.requireNonNull(admins, "admins");
    }

    /**
     * @param userId the account being rescued, named as the id the roster shows
     * @param replacement the new secret, checked against {@link AccountPolicy}, hashed, and zeroed in place
     */
    public void reset(Principal caller, String userId, char[] replacement, Instant now) {
        TenantId tenant = caller.tenant();
        RoleBasedAuthorizer.require(caller, Action.RESET_MEMBER_PASSWORD, tenant);

        UUID person = Uuids.user(userId);
        RoleBasedAuthorizer.requireRow(
                caller, Action.RESET_MEMBER_PASSWORD, ResourceType.MEMBERSHIP, tenant, person, person.toString());
        if (person.equals(caller.userId())) {
            throw new IllegalArgumentException("changing your own password is a different act: it proves you "
                    + "already know the current one, so use POST /api/v1/session/password");
        }
        if (AccountPolicy.weakPassword(replacement)) {
            throw new IllegalArgumentException("a password you are handing somebody has to be at least "
                    + AccountPolicy.MIN_PASSWORD_LENGTH + " characters");
        }
        // The membership read comes before the account read: an id that is not here and an id that belongs to
        // another tenant both answer through this one check, and ordering it first keeps the second question
        // from ever reaching a message that could distinguish them.
        if (users.rolesOf(person, tenant).isEmpty()) {
            throw new IllegalArgumentException(UserStore.NOT_IN_THIS_TENANT);
        }
        PlatformAdminGuard.requireTenantReach(person, caller, admins);
        UserAccount account =
                users.findById(person).orElseThrow(() -> new IllegalArgumentException(UserStore.NOT_IN_THIS_TENANT));
        if (!account.hasLocalSecret()) {
            throw new IllegalArgumentException(
                    "this account signs in through " + account.origin() + "; it has no local password to reset");
        }

        String hash = hasher.hash(replacement);
        Arrays.fill(replacement, (char) 0);

        unitOfWork.run(() -> {
            users.updatePasswordRequiringRotation(person, hash, now);
            // Every tenant: the credential is global, so the end of it is too. A reset that left the old
            // browser signed in would hand out a secret and let the person it was taken from keep working.
            int ended = sessions.revokeAll(person);
            audit.append(AuditEvent.of(
                    tenant,
                    caller.id(),
                    ACTION,
                    AuditTargets.USER + person,
                    AuditDetails.of(
                            "subject",
                            "password",
                            "outcome",
                            "reset",
                            "signedOut",
                            ended > 0,
                            "count",
                            ended,
                            "passwordRotation",
                            "required"),
                    now));
            return null;
        });
    }
}
