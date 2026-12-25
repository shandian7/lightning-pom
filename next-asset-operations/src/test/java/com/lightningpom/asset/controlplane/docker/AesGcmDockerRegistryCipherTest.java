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
package com.lightningpom.asset.controlplane.docker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.controlplane.crypto.AesGcmDockerRegistryCipher;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.docker.DockerRegistryCredentials;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

class AesGcmDockerRegistryCipherTest {

    private static final byte[] KEY = key((byte) 11);
    private static final byte[] OTHER = key((byte) 13);

    private static byte[] key(byte fill) {
        byte[] key = new byte[32];
        Arrays.fill(key, fill);
        return key;
    }

    @Test
    void aUsernameAndSecretRoundTripAndTheEnvelopeChangesEveryTime() {
        AesGcmDockerRegistryCipher cipher = new AesGcmDockerRegistryCipher(KEY);
        DockerRegistryCredentials credentials = new DockerRegistryCredentials("ops", "hunter2");

        SealedSecret first = cipher.seal(credentials);
        SealedSecret second = cipher.seal(credentials);

        assertEquals(credentials, cipher.open(first));
        assertTrue(first.ciphertext().startsWith("v1:"));
        assertFalse(first.ciphertext().contains("hunter2"));
        assertNotEquals(first.ciphertext(), second.ciphertext());
    }

    @Test
    void anotherKeyCannotOpenTheRowAndNeitherPrintsTheSecret() {
        SealedSecret sealed = new AesGcmDockerRegistryCipher(KEY).seal(new DockerRegistryCredentials("ops", "hunter2"));

        assertThrows(IllegalStateException.class, () -> new AesGcmDockerRegistryCipher(OTHER).open(sealed));
        assertFalse(new DockerRegistryCredentials("ops", "hunter2").toString().contains("hunter2"));
        assertFalse(sealed.toString().contains(sealed.ciphertext()));
    }
}
