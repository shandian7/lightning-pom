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
package com.lightningpom.identity.controlplane.security;

import com.lightningpom.controlplane.crypto.AesGcmBox;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.security.MfaSecretCipher;
import com.lightningpom.identity.core.identity.MfaUnavailableException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.UUID;

/**
 * AES-256-GCM over the same {@code v1:} envelope the asset credentials use, with the account id as associated
 * data.
 *
 * <p>The AAD is what keeps a sealed secret attached to its row: a ciphertext copied onto another account does not
 * decrypt, so "which account is this factor for" is answered by the cryptography rather than by trusting the
 * reader of the column.
 *
 * <p>The envelope itself is {@link AesGcmBox}: one implementation of nonce, tag and key-version, so a rotation
 * cannot fix the asset cipher and forget this one. What stays here is the key's availability policy and the
 * translation into the identity vocabulary - the box throws {@code IllegalStateException}, and a caller of a
 * second factor needs {@code MFA_UNAVAILABLE}.
 *
 * <p>The key is deliberately separate from the asset credential key. They protect different things and may be
 * rotated on different schedules, and a deployment that loses one should not lose the other's rows with it.
 *
 * <p>A missing or malformed key does not throw at construction: the process still starts, {@code GET /session}
 * still works, and the routes that need the key answer 503 with {@code MFA_UNAVAILABLE}. That is fail-closed and
 * observable, instead of a deployment that silently pretends nobody enrolled.
 */
public final class AesGcmMfaSecretCipher implements MfaSecretCipher {

    private static final int KEY_BYTES = 32;

    private final AesGcmBox box;
    private final String problem;

    /** @param base64Key the 32-byte key in Base64, or blank when the deployment has not configured one */
    public AesGcmMfaSecretCipher(String base64Key) {
        if (base64Key == null || base64Key.isBlank()) {
            this.box = null;
            this.problem = "no MFA key is configured; set LIGHTNINGPOM_MFA_KEY to the Base64 of 32 random bytes";
            return;
        }
        byte[] decoded;
        try {
            decoded = Base64.getDecoder().decode(base64Key.trim());
        } catch (IllegalArgumentException _) {
            this.box = null;
            this.problem = "LIGHTNINGPOM_MFA_KEY is not valid Base64";
            return;
        }
        if (decoded.length != KEY_BYTES) {
            this.box = null;
            this.problem = "LIGHTNINGPOM_MFA_KEY must decode to " + KEY_BYTES + " bytes, not " + decoded.length;
            return;
        }
        this.box = new AesGcmBox(decoded, "MFA secret");
        this.problem = null;
    }

    public boolean available() {
        return problem == null;
    }

    public String problem() {
        return problem;
    }

    @Override
    public String encrypt(UUID userId, byte[] secret) {
        requireAvailable();
        try {
            return box.seal(secret, aad(userId)).ciphertext();
        } catch (RuntimeException e) {
            throw new MfaUnavailableException("cannot seal this account's TOTP secret", e);
        }
    }

    @Override
    public byte[] decrypt(UUID userId, String envelope) {
        requireAvailable();
        try {
            return box.openBytes(new SealedSecret(envelope, 1), aad(userId));
        } catch (RuntimeException e) {
            throw new MfaUnavailableException(
                    "this deployment's MFA key cannot open the stored registration; it was sealed by another key", e);
        }
    }

    private void requireAvailable() {
        if (problem != null) {
            throw new MfaUnavailableException(problem);
        }
    }

    private static byte[] aad(UUID userId) {
        return ("user/" + userId).getBytes(StandardCharsets.UTF_8);
    }
}
