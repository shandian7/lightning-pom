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
package com.lightningpom.asset.controlplane.asset;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.asset.AssetCredentials;
import com.lightningpom.core.asset.SealedSecret;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

class AesGcmAssetSecretCipherTest {

    private static final byte[] KEY = key((byte) 7);
    private static final byte[] OTHER = key((byte) 9);

    private static byte[] key(byte fill) {
        byte[] key = new byte[32];
        Arrays.fill(key, fill);
        return key;
    }

    @Test
    void aPasswordAndAKeyBothRoundTrip() {
        AesGcmAssetSecretCipher cipher = new AesGcmAssetSecretCipher(KEY);

        AssetCredentials password = AssetCredentials.password("hunter2");
        assertEquals(password, cipher.open(cipher.seal(password)));

        AssetCredentials key = AssetCredentials.privateKey(
                "-----BEGIN PRIVATE KEY-----\nabc\n-----END PRIVATE KEY-----", "pass phrase");
        assertEquals(key, cipher.open(cipher.seal(key)));
    }

    @Test
    void theEnvelopeIsNotThePlaintextAndChangesEveryTime() {
        AesGcmAssetSecretCipher cipher = new AesGcmAssetSecretCipher(KEY);
        AssetCredentials credentials = AssetCredentials.password("hunter2");

        SealedSecret first = cipher.seal(credentials);
        SealedSecret second = cipher.seal(credentials);

        assertTrue(first.ciphertext().startsWith("v1:"));
        assertFalse(first.ciphertext().contains("hunter2"));
        assertNotEquals(first.ciphertext(), second.ciphertext(), "a fresh nonce per seal is what makes the two differ");
    }

    @Test
    void anotherKeyCannotOpenTheRow() {
        SealedSecret sealed = new AesGcmAssetSecretCipher(KEY).seal(AssetCredentials.password("hunter2"));

        IllegalStateException failure =
                assertThrows(IllegalStateException.class, () -> new AesGcmAssetSecretCipher(OTHER).open(sealed));

        assertTrue(failure.getMessage().contains("another key"), failure.getMessage());
    }

    @Test
    void anotherKeyVersionIsRefused() {
        SealedSecret sealed = new AesGcmAssetSecretCipher(KEY).seal(AssetCredentials.password("hunter2"));

        IllegalStateException failure = assertThrows(
                IllegalStateException.class,
                () -> new AesGcmAssetSecretCipher(KEY).open(new SealedSecret(sealed.ciphertext(), 2)));

        assertTrue(failure.getMessage().contains("key version"), failure.getMessage());
    }

    @Test
    void aTamperedEnvelopeIsRefused() {
        AesGcmAssetSecretCipher cipher = new AesGcmAssetSecretCipher(KEY);
        SealedSecret sealed = cipher.seal(AssetCredentials.password("hunter2"));
        char[] text = sealed.ciphertext().toCharArray();
        text[text.length - 2] = text[text.length - 2] == 'A' ? 'B' : 'A';

        assertThrows(
                IllegalStateException.class,
                () -> cipher.open(new SealedSecret(new String(text), sealed.keyVersion())));
    }

    @Test
    void neitherTheSealedSecretNorTheCredentialsPrintThemselves() {
        AssetCredentials credentials = AssetCredentials.password("hunter2");
        SealedSecret sealed = new AesGcmAssetSecretCipher(KEY).seal(credentials);

        assertFalse(credentials.toString().contains("hunter2"));
        assertFalse(sealed.toString().contains(sealed.ciphertext()));
    }
}
