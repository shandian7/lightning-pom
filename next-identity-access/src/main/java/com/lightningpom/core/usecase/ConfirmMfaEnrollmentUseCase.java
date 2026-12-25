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
package com.lightningpom.core.usecase;

import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.identity.MfaAlreadyEnrolledException;
import com.lightningpom.core.identity.MfaCodeRejectedException;
import com.lightningpom.core.identity.MfaEnrollmentSupersededException;
import com.lightningpom.core.identity.MfaNotEnrolledException;
import com.lightningpom.core.identity.MfaStore;
import com.lightningpom.core.port.SessionRegistry;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.MfaSecretCipher;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Totp;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Turns a pending enrollment into a real second factor, and signs every other browser out.
 *
 * <p>Other sessions are ended because they were opened with one factor. Keeping them would mean a stolen session
 * never has to meet the authenticator that was just enrolled for its owner.
 */
public final class ConfirmMfaEnrollmentUseCase {

    public static final String ACTION = "identity.mfa.enroll";

    private final MfaStore store;
    private final MfaSecretCipher cipher;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;
    private final SessionRegistry sessions;

    public ConfirmMfaEnrollmentUseCase(
            MfaStore store,
            MfaSecretCipher cipher,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            SessionRegistry sessions) {
        this.store = Objects.requireNonNull(store, "store");
        this.cipher = Objects.requireNonNull(cipher, "cipher");
        this.audit = Objects.requireNonNull(audit, "audit");
        this.unitOfWork = Objects.requireNonNull(unitOfWork, "unitOfWork");
        this.sessions = Objects.requireNonNull(sessions, "sessions");
    }

    public void confirm(Principal caller, String code, String currentDigest, Instant now) {
        UUID userId = caller.userId();
        MfaStore.MfaRecord record = store.find(userId)
                .filter(candidate -> !candidate.confirmed())
                .orElseThrow(MfaNotEnrolledException::new);
        byte[] secret = cipher.decrypt(userId, record.secretCiphertext());
        Totp.Verification verification = Totp.verify(secret, code, now, record.lastUsedStep());
        if (!verification.accepted()) {
            throw new MfaCodeRejectedException(verification.replayed());
        }

        unitOfWork.run(() -> {
            if (!store.confirm(userId, record.secretCiphertext(), verification.step(), now)) {
                if (store.find(userId).filter(MfaStore.MfaRecord::confirmed).isPresent()) {
                    throw new MfaAlreadyEnrolledException();
                }
                throw new MfaEnrollmentSupersededException();
            }
            audit.append(AuditEvent.of(
                    caller.tenant(),
                    caller.id(),
                    ACTION,
                    AuditTargets.USER + userId,
                    AuditDetails.of("subject", "mfa", "outcome", "enrolled"),
                    now));
            evictOthers(userId, currentDigest);
            return null;
        });
    }

    private void evictOthers(UUID userId, String currentDigest) {
        if (currentDigest == null || currentDigest.isBlank()) {
            sessions.revokeAll(userId);
        } else {
            sessions.revokeAllExcept(userId, currentDigest);
        }
    }
}
