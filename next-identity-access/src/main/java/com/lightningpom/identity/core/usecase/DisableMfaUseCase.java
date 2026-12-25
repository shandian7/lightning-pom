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
import com.lightningpom.core.identity.MfaCodeRejectedException;
import com.lightningpom.core.identity.MfaEnrollmentSupersededException;
import com.lightningpom.core.identity.MfaNotEnrolledException;
import com.lightningpom.core.identity.MfaStore;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.port.SessionRegistry;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.MfaPolicy;
import com.lightningpom.core.security.MfaSecretCipher;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Totp;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Removes the caller's own second factor, proving possession of it first.
 *
 * <p>Enrollment is optional by default, so every account may switch off a factor it enabled. A deployment that
 * explicitly enforces role-based enrollment keeps the stricter rule: OWNER and OPERATOR cannot disable the factor
 * while they hold those roles, and only an OWNER can reset it.
 */
public final class DisableMfaUseCase {

    public static final String ACTION = "identity.mfa.disable";

    private final MfaStore store;
    private final MfaSecretCipher cipher;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;
    private final SessionRegistry sessions;
    private final UserStore users;
    private final boolean enforceRequiredRoles;

    public DisableMfaUseCase(
            MfaStore store,
            MfaSecretCipher cipher,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            SessionRegistry sessions,
            UserStore users) {
        this(store, cipher, audit, unitOfWork, sessions, users, false);
    }

    public DisableMfaUseCase(
            MfaStore store,
            MfaSecretCipher cipher,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            SessionRegistry sessions,
            UserStore users,
            boolean enforceRequiredRoles) {
        this.store = Objects.requireNonNull(store, "store");
        this.cipher = Objects.requireNonNull(cipher, "cipher");
        this.audit = Objects.requireNonNull(audit, "audit");
        this.unitOfWork = Objects.requireNonNull(unitOfWork, "unitOfWork");
        this.sessions = Objects.requireNonNull(sessions, "sessions");
        this.users = Objects.requireNonNull(users, "users");
        this.enforceRequiredRoles = enforceRequiredRoles;
    }

    public void disable(Principal caller, String code, String currentDigest, Instant now) {
        UUID userId = caller.userId();
        // The factor is a global row, so an enforced role rule cannot be read from the tenant this request happens
        // to stand in. An OWNER of A who is only an OBSERVER of B must not delete a factor that still guards A.
        if (enforceRequiredRoles) {
            boolean privilegedAnywhere = users.membershipsOf(userId).stream()
                    .anyMatch(membership -> MfaPolicy.requiredFor(membership.roles()));
            if (privilegedAnywhere) {
                throw new AuthorizationException(
                        "this account holds a role that requires a second factor in at least one tenant; only an OWNER"
                                + " can reset it, and the person must enroll again on the next sign-in");
            }
        }
        MfaStore.MfaRecord record =
                store.find(userId).filter(MfaStore.MfaRecord::confirmed).orElseThrow(MfaNotEnrolledException::new);
        byte[] secret = cipher.decrypt(userId, record.secretCiphertext());
        Totp.Verification verification = Totp.verify(secret, code, now, record.lastUsedStep());
        if (!verification.accepted()) {
            throw new MfaCodeRejectedException(verification.replayed());
        }

        unitOfWork.run(() -> {
            if (!store.deleteIfMatches(userId, record.secretCiphertext())) {
                throw new MfaEnrollmentSupersededException();
            }
            audit.append(AuditEvent.of(
                    caller.tenant(),
                    caller.id(),
                    ACTION,
                    AuditTargets.USER + userId,
                    AuditDetails.of("subject", "mfa", "outcome", "disabled"),
                    now));
            if (currentDigest == null || currentDigest.isBlank()) {
                sessions.revokeAll(userId);
            } else {
                sessions.revokeAllExcept(userId, currentDigest);
            }
            return null;
        });
    }
}
