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
package com.lightningpom.system.controlplane.variable;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.credential.CredentialKeyring;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * The tenant variable's envelope: one value, one seal, the version travelling with it.
 *
 * <p>The class is thin on purpose - {@code AesGcmBox} owns the cryptography and is covered there. What belongs
 * here is the wiring a caller could get wrong: which keyring version seals, that the plaintext never survives into
 * the stored form, and that a row sealed by another deployment's key is refused rather than guessed at.
 */
class AesGcmTenantVariableCipherTest {

    private static final byte[] KEY = new byte[32];
    private static final byte[] OTHER_KEY = new byte[32];

    static {
        java.util.Arrays.fill(KEY, (byte) 0x11);
        java.util.Arrays.fill(OTHER_KEY, (byte) 0x22);
    }

    private static AesGcmTenantVariableCipher cipherFor(byte[] key) {
        return new AesGcmTenantVariableCipher(new CredentialKeyring(Map.of(1, key), 1));
    }

    @Test
    void opensBackWhatItSealedUnderTheActiveVersion() {
        AesGcmTenantVariableCipher cipher = cipherFor(KEY);
        SealedSecret sealed = cipher.seal("value");

        assertEquals(1, sealed.keyVersion());
        assertEquals("value", cipher.open(sealed));
    }

    @Test
    void storesNoPlaintextInTheEnvelope() {
        AesGcmTenantVariableCipher cipher = cipherFor(KEY);
        SealedSecret sealed = cipher.seal("s3cret");

        assertFalse(sealed.ciphertext().contains("s3cret"));
        assertEquals("SealedSecret[redacted, keyVersion=1]", sealed.toString());
    }

    @Test
    void refusesARowSealedByAnotherDeploymentsKey() {
        SealedSecret sealed = cipherFor(KEY).seal("value");
        assertThrows(IllegalStateException.class, () -> cipherFor(OTHER_KEY).open(sealed));
    }

    @Test
    void refusesAnEnvelopeThatDoesNotCarryItsVersion() {
        assertThrows(IllegalStateException.class, () -> cipherFor(KEY).open(new SealedSecret("plain text", 1)));
    }
}
