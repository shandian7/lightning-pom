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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.identity.core.identity.MfaUnavailableException;
import java.util.Base64;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class AesGcmMfaSecretCipherTest {

    private static final String KEY = Base64.getEncoder().encodeToString(new byte[32]);

    @Test
    void aSecretRoundTripsAndTheEnvelopeNamesItsVersion() {
        AesGcmMfaSecretCipher cipher = new AesGcmMfaSecretCipher(KEY);
        UUID user = UUID.randomUUID();
        byte[] secret = {1, 2, 3, 4, 5};

        String sealed = cipher.encrypt(user, secret);

        assertTrue(cipher.available());
        assertTrue(sealed.startsWith("v1:"));
        assertFalse(sealed.contains(Base64.getEncoder().encodeToString(secret)));
        assertArrayEquals(secret, cipher.decrypt(user, sealed));
    }

    @Test
    void aCiphertextDoesNotOpenForAnotherAccount() {
        AesGcmMfaSecretCipher cipher = new AesGcmMfaSecretCipher(KEY);
        String sealed = cipher.encrypt(UUID.randomUUID(), new byte[] {9, 9});

        MfaUnavailableException refusal =
                assertThrows(MfaUnavailableException.class, () -> cipher.decrypt(UUID.randomUUID(), sealed));
        assertTrue(refusal.getMessage().contains("cannot open"));
    }

    @Test
    void aTamperedEnvelopeIsRefusedRatherThanReturningAnotherSecret() {
        AesGcmMfaSecretCipher cipher = new AesGcmMfaSecretCipher(KEY);
        UUID user = UUID.randomUUID();
        String sealed = cipher.encrypt(user, new byte[] {1, 2, 3});
        byte[] raw = Base64.getDecoder().decode(sealed.substring("v1:".length()));
        raw[raw.length - 1] ^= 0x7F;
        String tampered = "v1:" + Base64.getEncoder().encodeToString(raw);

        assertThrows(MfaUnavailableException.class, () -> cipher.decrypt(user, tampered));
    }

    @Test
    void aMissingOrMalformedKeyFailsClosedInsteadOfSkippingTheFactor() {
        AesGcmMfaSecretCipher missing = new AesGcmMfaSecretCipher("");
        assertFalse(missing.available());
        assertThrows(MfaUnavailableException.class, () -> missing.encrypt(UUID.randomUUID(), new byte[] {1}));

        AesGcmMfaSecretCipher shortKey =
                new AesGcmMfaSecretCipher(Base64.getEncoder().encodeToString(new byte[16]));
        assertFalse(shortKey.available());
        assertEquals(true, shortKey.problem().contains("32 bytes"));
    }
}
