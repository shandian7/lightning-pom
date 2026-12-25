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
import com.lightningpom.core.audit.AuditActions;
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.identity.UserAccount;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.port.OidcIdentityStore;
import com.lightningpom.core.port.SessionRegistry;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.identity.core.identity.OidcIdentity;
import com.lightningpom.identity.core.identity.OidcLoginRejectedException;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Binds an external identity to the account that is already signed in, and lets an owner undo one.
 *
 * <p>This is the door {@link com.lightningpom.identity.core.identity.ResolveOidcLoginUseCase} sends privileged accounts to.
 * Automatic claim matching is deliberately unavailable to OWNER and OPERATOR because a claim proves what the
 * issuer controls, not who is holding the browser; the person must instead prove the local account (by having a
 * session that already passed its second factor) and then prove the external one (by completing the flow). The
 * subject is written to the account the session names, never to an account a claim names, so the takeover window
 * the automatic path had is structurally absent rather than merely narrowed.
 *
 * <p><b>Why unbinding ends the target's sessions.</b> A binding that was made by mistake or by an attacker is a
 * working sign-in path. Deleting the row stops the next sign-in; leaving the sessions that path already opened
 * alive would leave the person it was taken from sharing their account for up to the session lifetime. The
 * revocation is the same "from the next request" guarantee the other credential routes give, in every tenant.
 *
 * <p>Unbinding is an OWNER act bounded by the roster: the target must hold a role in the tenant the caller stands
 * in. The account itself is global, like every other credential write, so the reach check is the tenant's, not the
 * row's.
 */
public final class BindOidcIdentityUseCase {

    /**
     * The two verbs are declared here because this class appends the rows, and its callers have always read
     * them from here; the values live in {@link AuditActions} so the sign-in resolver can write the same verb
     * without identity depending on this package.
     */
    public static final String BIND_ACTION = AuditActions.OIDC_BIND;

    public static final String UNBIND_ACTION = AuditActions.OIDC_UNBIND;

    private final UserStore users;
    private final OidcIdentityStore identities;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;
    private final SessionRegistry sessions;

    public BindOidcIdentityUseCase(
            UserStore users,
            OidcIdentityStore identities,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            SessionRegistry sessions) {
        this.users = Objects.requireNonNull(users, "users");
        this.identities = Objects.requireNonNull(identities, "identities");
        this.audit = Objects.requireNonNull(audit, "audit");
        this.unitOfWork = Objects.requireNonNull(unitOfWork, "unitOfWork");
        this.sessions = Objects.requireNonNull(sessions, "sessions");
    }

    /**
     * Binds {@code identity} to the caller's own account.
     *
     * @return whether this call wrote the row; {@code false} means the same subject was already bound here, which
     *     is the retry case and not an error
     * @throws OidcLoginRejectedException when the subject belongs to somebody else, or the account is gone or
     *     disabled - the same reason vocabulary the sign-in path uses, so the transport keeps one failure shape
     */
    public boolean bind(Principal caller, OidcIdentity identity, Instant now) {
        Objects.requireNonNull(caller, "caller");
        Objects.requireNonNull(identity, "identity");
        Objects.requireNonNull(now, "now");

        UUID userId = caller.userId();
        UserAccount account = users.findById(userId)
                .orElseThrow(() -> new OidcLoginRejectedException(OidcLoginRejectedException.Reason.NO_LOCAL_ACCOUNT));
        if (!account.isActive()) {
            throw new OidcLoginRejectedException(OidcLoginRejectedException.Reason.DISABLED);
        }

        Optional<UUID> existing = identities.findUserId(identity.issuer(), identity.subject());
        if (existing.isPresent()) {
            if (existing.get().equals(userId)) {
                return false;
            }
            throw new OidcLoginRejectedException(OidcLoginRejectedException.Reason.BINDING_CONFLICT);
        }

        AtomicBoolean written = new AtomicBoolean(false);
        unitOfWork.run(() -> {
            if (!identities.bindIfAbsent(userId, identity.issuer(), identity.subject(), identity.email(), now)) {
                Optional<UUID> raced = identities.findUserId(identity.issuer(), identity.subject());
                if (raced.isEmpty() || !raced.get().equals(userId)) {
                    throw new OidcLoginRejectedException(OidcLoginRejectedException.Reason.BINDING_CONFLICT);
                }
                return null;
            }
            written.set(true);
            audit.append(AuditEvent.of(
                    caller.tenant(),
                    caller.id(),
                    BIND_ACTION,
                    AuditTargets.USER + userId,
                    AuditDetails.of("issuer", identity.issuer(), "subject", identity.subject(), "via", "explicit"),
                    now));
            return null;
        });
        return written.get();
    }

    /**
     * Removes the binding a named account holds under one issuer and ends that account's sessions.
     *
     * @param targetUserId the roster's id for the account, not a login name
     * @param issuer the issuer whose binding is being removed; the value the sign-in log names
     */
    public void unbind(Principal caller, UUID targetUserId, String issuer, Instant now) {
        Objects.requireNonNull(caller, "caller");
        Objects.requireNonNull(targetUserId, "targetUserId");
        Objects.requireNonNull(now, "now");
        if (issuer == null || issuer.isBlank()) {
            throw new IllegalArgumentException("issuer is required: a binding is keyed by the issuer that made it");
        }
        TenantId tenant = caller.tenant();
        RoleBasedAuthorizer.require(caller, Action.MANAGE_IDENTITIES, tenant);

        // Membership first, for the same reason the password reset orders it that way: one sentence answers both
        // "no such account" and "not one of yours", and the second question never reaches a different message.
        if (users.rolesOf(targetUserId, tenant).isEmpty()) {
            throw new IllegalArgumentException(UserStore.NOT_IN_THIS_TENANT);
        }

        unitOfWork.run(() -> {
            boolean removed = identities.unbind(targetUserId, issuer);
            if (!removed) {
                throw new IllegalArgumentException("this account holds no binding for issuer " + issuer);
            }
            int ended = sessions.revokeAll(targetUserId);
            audit.append(AuditEvent.of(
                    tenant,
                    caller.id(),
                    UNBIND_ACTION,
                    AuditTargets.USER + targetUserId,
                    AuditDetails.of("issuer", issuer, "outcome", "unbound", "signedOut", ended > 0, "count", ended),
                    now));
            return null;
        });
    }
}
