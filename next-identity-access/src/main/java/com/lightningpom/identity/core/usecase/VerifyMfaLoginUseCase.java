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

import com.lightningpom.core.identity.MfaStore;
import com.lightningpom.core.security.MfaSecretCipher;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Totp;
import com.lightningpom.identity.core.identity.MfaLoginOutcome;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * The second-factor half of a sign-in, called only after the password has been proved.
 *
 * <p>{@code NOT_REQUIRED} covers both "never enrolled" and "enrollment started but never confirmed": a half-finished
 * registration is not a factor and must not challenge the sign-in. Role-based enrollment enforcement is a separate
 * request-time guard; this use case challenges only accounts that confirmed an authenticator themselves.
 */
public final class VerifyMfaLoginUseCase {

    private final MfaStore store;
    private final MfaSecretCipher cipher;

    public VerifyMfaLoginUseCase(MfaStore store, MfaSecretCipher cipher) {
        this.store = Objects.requireNonNull(store, "store");
        this.cipher = Objects.requireNonNull(cipher, "cipher");
    }

    public MfaLoginOutcome verify(Principal caller, String code, Instant now) {
        UUID userId = caller.userId();
        Optional<MfaStore.MfaRecord> found = store.find(userId);
        if (found.isEmpty() || !found.get().confirmed()) {
            return MfaLoginOutcome.NOT_REQUIRED;
        }
        if (code == null || code.isBlank()) {
            return MfaLoginOutcome.REQUIRED;
        }
        MfaStore.MfaRecord record = found.get();
        byte[] secret = cipher.decrypt(userId, record.secretCiphertext());
        Totp.Verification verification = Totp.verify(secret, code, now, record.lastUsedStep());
        if (verification.accepted()) {
            return store.consumeStep(userId, record.secretCiphertext(), verification.step(), now)
                    ? MfaLoginOutcome.OK
                    : MfaLoginOutcome.REPLAYED;
        }
        return verification.replayed() ? MfaLoginOutcome.REPLAYED : MfaLoginOutcome.INVALID;
    }
}
