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
package com.lightningpom.gateway.controlplane.crypto;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.controlplane.crypto.AesGcmBox;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.credential.CredentialKeyring;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** A keyring seals with its active version and opens rows by the version they name. */
class CredentialKeyringTest {

    private static final byte[] KEY_ONE = new byte[32];
    private static final byte[] KEY_TWO = new byte[32];

    static {
        for (int i = 0; i < 32; i++) {
            KEY_ONE[i] = (byte) (i + 1);
            KEY_TWO[i] = (byte) (i + 41);
        }
    }

    @Test
    void sealUsesTheActiveVersionAndOpenSelectsByRowVersion() {
        AesGcmBox old = new AesGcmBox(KEY_ONE, "asset credential");
        SealedSecret v1 = old.seal("old-secret");

        CredentialKeyring ring = new CredentialKeyring(Map.of(1, KEY_ONE, 2, KEY_TWO), 2);
        AesGcmBox box = new AesGcmBox(ring, "asset credential");

        SealedSecret v2 = box.seal("new-secret");
        assertEquals(2, v2.keyVersion());
        assertTrue(v2.ciphertext().startsWith("v2:"), "the envelope names the version that opens it");

        assertEquals("old-secret", box.open(v1), "an old row still opens by its own version");
        assertEquals("new-secret", box.open(v2));
    }

    @Test
    void anUnknownVersionIsRefusedRatherThanReportedAsEmpty() {
        AesGcmBox box = new AesGcmBox(new CredentialKeyring(Map.of(1, KEY_ONE), 1), "asset credential");
        SealedSecret unknown = new SealedSecret("v2:AAAA", 2);

        assertThrows(IllegalStateException.class, () -> box.open(unknown));
    }
}
