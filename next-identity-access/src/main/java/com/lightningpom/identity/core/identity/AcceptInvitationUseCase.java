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
package com.lightningpom.identity.core.identity;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.identity.AccountInvitationStore;
import com.lightningpom.core.identity.InvitationRecord;
import com.lightningpom.core.identity.LoginNameAlreadyTakenException;
import com.lightningpom.core.identity.TenantStatus;
import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.identity.UserAccount;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.PasswordHasher;
import com.lightningpom.core.security.Role;
import java.time.Instant;
import java.util.Arrays;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Turns a valid invitation into an account and a membership, and hands the caller what it needs to sign in.
 *
 * <p>This is the one use case in the delivery that is reachable without a {@link com.lightningpom.core.security.Principal}:
 * the person accepting has no identity yet, which is why it lives beside {@code ResolveOidcLoginUseCase} in this
 * package rather than in {@code core.usecase} - that package's rule is that every entry names its caller first,
 * and an entry with no caller cannot keep it. Nothing it accepts can name a tenant, a role, or a login name -
 * all three come from the invitation row, so the secret proves knowledge of the invitation and nothing else.
 *
 * <p>The order of refusals matters. Unknown, expired, accepted and revoked answer one sentence, because the
 * secret is a credential and "this one existed but ran out" is a fact about a credential. Only after the row is
 * known to be usable may the answer get specific, and then it must: a weak password and an already-taken login
 * name are both things the person can act on.
 *
 * <p>The claim and the account write share one transaction. If the account cannot be written - typically the
 * login name was taken by a concurrent creation after the check above - the claim rolls back, so the invitation
 * is still there to be retried rather than burned by a failed attempt.
 *
 * <p>The password is hashed here and zeroed immediately. The account is {@code UserAccount.local}, not
 * {@code localAwaitingRotation}: the person chose this secret themselves, and a rotation gate would ask them to
 * replace what they just typed.
 */
public final class AcceptInvitationUseCase {

    public static final String ACTION = "identity.invitation.accept";

    private final UserStore users;
    private final AccountInvitationStore invitations;
    private final TenantStore tenants;
    private final PasswordHasher hasher;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;

    public AcceptInvitationUseCase(
            UserStore users,
            AccountInvitationStore invitations,
            TenantStore tenants,
            PasswordHasher hasher,
            AuditRecorder audit,
            UnitOfWork unitOfWork) {
        this.users = Objects.requireNonNull(users, "users");
        this.invitations = Objects.requireNonNull(invitations, "invitations");
        this.tenants = Objects.requireNonNull(tenants, "tenants");
        this.hasher = Objects.requireNonNull(hasher, "hasher");
        this.audit = Objects.requireNonNull(audit, "audit");
        this.unitOfWork = Objects.requireNonNull(unitOfWork, "unitOfWork");
    }

    public Accepted accept(String code, char[] password, Instant now) {
        if (code == null || code.isBlank()) {
            throw new InvitationRejectedException("no invitation code was presented");
        }
        String digest;
        try {
            digest = InvitationCode.digestOf(code);
        } catch (IllegalArgumentException blank) {
            throw new InvitationRejectedException("no invitation code was presented");
        }

        InvitationRecord invitation = invitations
                .find(digest)
                .orElseThrow(() -> new InvitationRejectedException("no invitation has that digest"));
        if (!invitation.usable(now)) {
            throw new InvitationRejectedException("the invitation is no longer usable at " + now);
        }
        requireActiveTenant(invitation.tenant());
        if (AccountPolicy.weakPassword(password)) {
            throw new IllegalArgumentException(
                    "a password has to be at least " + AccountPolicy.MIN_PASSWORD_LENGTH + " characters");
        }
        if (users.findByLogin(invitation.loginName()).isPresent()) {
            // Deliberately specific, and only reachable with a usable invitation: the person holding it can tell
            // the inviter what to do next, and "that name is taken" is not an enumeration answer here - the
            // invitation already named the account this person was meant to become. 409 rather than the general
            // invitation refusal, because nothing is wrong with the invitation itself; the name is.
            throw new LoginNameAlreadyTakenException(
                    invitation.loginName(),
                    "this invitation can no longer create an account; ask the owner who invited you to grant that"
                            + " account a role instead, or to send an invitation under another name");
        }

        String hash = hasher.hash(password);
        Arrays.fill(password, '\0');
        String rolesNamed = invitation.roles().stream()
                .map(Enum::name)
                .sorted()
                .reduce((a, b) -> a + "," + b)
                .orElse("");

        UserAccount account = unitOfWork.run(() -> {
            requireActiveTenant(invitation.tenant());
            if (invitations.redeem(invitation.id(), digest, now) == 0) {
                throw new InvitationRejectedException("another acceptance claimed the invitation first");
            }
            UserAccount created =
                    UserAccount.local(UUID.randomUUID(), invitation.loginName(), invitation.displayName(), hash, now);
            users.save(created, invitation.tenant(), invitation.roles(), now);
            audit.append(AuditEvent.of(
                    invitation.tenant(),
                    created.id().toString(),
                    ACTION,
                    AuditTargets.USER + created.id(),
                    AuditDetails.of("username", created.loginName(), "roles", rolesNamed, "outcome", "accepted"),
                    now));
            return created;
        });

        return new Accepted(account, invitation.tenant(), invitation.roles());
    }

    private void requireActiveTenant(TenantId tenant) {
        if (tenants.statusOf(tenant) != TenantStatus.ACTIVE) {
            throw new InvitationRejectedException("the invitation tenant is not active");
        }
    }

    /** Everything the transport needs to build a {@code Principal} and open a session. */
    public record Accepted(UserAccount account, TenantId tenant, Set<Role> roles) {}
}
