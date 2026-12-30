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

import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.identity.AccountInvitationStore;
import com.lightningpom.core.identity.InvitationRecord;
import com.lightningpom.core.identity.LoginNameAlreadyTakenException;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResolvedScope;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.core.security.RolePolicy;
import com.lightningpom.identity.core.identity.AccountPolicy;
import com.lightningpom.identity.core.identity.InvitationCode;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Mints an invitation that will create one account when it is accepted.
 *
 * <p>The difference from {@code CreateUserUseCase} is who chooses the secret. There, an OWNER types an initial
 * password and hands it over, so the account has to be marked as still owing a rotation. Here the account does
 * not exist yet: the invited person sets their own password on the accepting request, so nothing an
 * administrator knows ever opens the account.
 *
 * <p>The login name is checked before the row is written, unlike account creation where the unique index is the
 * only answer trusted. The difference is what a collision means: an OWNER inviting somebody needs to hear "that
 * name already exists, grant it a role instead" while they are still on the screen, and there is no account row
 * yet that a race could corrupt. When two invitations with one name do race, the accepting request is the one
 * that meets the index.
 *
 * <p>The secret is returned to the caller and stored only as a digest. It never appears in the audit detail, in
 * a list, or in any later read - the invitation's own id is what the interface shows once the dialog closes.
 */
public final class CreateInvitationUseCase {

    public static final String ACTION = "identity.invitation.create";

    /** What the interface offers when it does not ask; long enough to survive a working day, short enough to leak little. */
    public static final Duration DEFAULT_TTL = Duration.ofHours(72);

    public static final Duration MIN_TTL = Duration.ofHours(1);
    public static final Duration MAX_TTL = Duration.ofHours(168);

    private final UserStore users;
    private final AccountInvitationStore invitations;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;

    public CreateInvitationUseCase(
            UserStore users, AccountInvitationStore invitations, AuditRecorder audit, UnitOfWork unitOfWork) {
        this.users = Objects.requireNonNull(users, "users");
        this.invitations = Objects.requireNonNull(invitations, "invitations");
        this.audit = Objects.requireNonNull(audit, "audit");
        this.unitOfWork = Objects.requireNonNull(unitOfWork, "unitOfWork");
    }

    public Issued create(
            Principal caller, String loginName, String displayName, Set<Role> roles, Duration ttl, Instant now) {
        RoleBasedAuthorizer.require(caller, Action.PROVISION_USER, caller.tenant());

        requireValidLoginName(loginName);
        rejectExistingAccount(loginName);
        requireMembershipPartOfInvitation(roles);
        requireTenantWideMembershipScope(caller);
        RolePolicy.requireLegacyRolesSubset(caller, roles);
        requireTtl(ttl);
        String shown = requireDisplayName(loginName, displayName);

        InvitationCode code = InvitationCode.issue(ttl, now);
        UUID id = UUID.randomUUID();
        String rolesNamed = roles.stream()
                .map(Enum::name)
                .sorted()
                .reduce((a, b) -> a + "," + b)
                .orElse("");

        unitOfWork.run(() -> {
            invitations.save(new InvitationRecord(
                    id,
                    code.digest(),
                    caller.tenant(),
                    loginName,
                    shown,
                    roles,
                    caller.id(),
                    now,
                    code.expiresAt(),
                    null,
                    null));
            audit.append(AuditEvent.of(
                    caller.tenant(),
                    caller.id(),
                    ACTION,
                    AuditTargets.USER + loginName,
                    AuditDetails.of("username", loginName, "roles", rolesNamed, "expiresAt", code.expiresAt()),
                    now));
            return null;
        });

        return new Issued(id, code.secret(), code.expiresAt());
    }

    /**
     * The secret is part of this answer and of nothing else this delivery returns: once the caller closes the
     * dialog, the invitation can only be revoked or waited for.
     */
    public record Issued(UUID id, String code, Instant expiresAt) {}

    private static void requireValidLoginName(String loginName) {
        if (!AccountPolicy.validLoginName(loginName)) {
            throw new IllegalArgumentException("an invitation needs a valid login name: "
                    + AccountPolicy.loginNameRules() + "; got: " + shorten(loginName));
        }
    }

    private void rejectExistingAccount(String loginName) {
        if (users.findByLogin(loginName).isPresent()) {
            throw new LoginNameAlreadyTakenException(
                    loginName,
                    "an existing account joins a tenant through the membership grant, not through an invitation");
        }
    }

    private static void requireMembershipPartOfInvitation(Set<Role> roles) {
        if (roles == null || roles.isEmpty()) {
            throw new IllegalArgumentException("an invited account with no role could not sign in;"
                    + " a membership has to be part of the invitation");
        }
    }

    private static void requireTenantWideMembershipScope(Principal caller) {
        ResolvedScope membershipScope = RoleBasedAuthorizer.requireRows(
                caller, Action.PROVISION_USER, ResourceType.MEMBERSHIP, caller.tenant());
        if (!membershipScope.tenantWide()) {
            throw new AuthorizationException("a new membership requires tenant-wide membership scope");
        }
    }

    private static void requireTtl(Duration ttl) {
        if (ttl == null || ttl.compareTo(MIN_TTL) < 0 || ttl.compareTo(MAX_TTL) > 0) {
            throw new IllegalArgumentException(
                    "an invitation lasts between " + MIN_TTL.toHours() + " and " + MAX_TTL.toHours() + " hours");
        }
    }

    private static String requireDisplayName(String loginName, String displayName) {
        String shown = displayName == null || displayName.isBlank() ? loginName : displayName.trim();
        if (shown.length() > AccountPolicy.MAX_DISPLAY_NAME_CHARS) {
            throw new IllegalArgumentException("a display name is at most " + AccountPolicy.MAX_DISPLAY_NAME_CHARS
                    + " characters, got " + shown.length());
        }
        return shown;
    }

    private static String shorten(String value) {
        if (value == null) {
            return "nothing";
        }
        return value.length() <= 80 ? value : value.substring(0, 80) + "…";
    }
}
