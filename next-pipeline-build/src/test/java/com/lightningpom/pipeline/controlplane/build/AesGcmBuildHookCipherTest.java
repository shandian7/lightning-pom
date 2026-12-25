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
package com.lightningpom.pipeline.controlplane.build;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.lightningpom.core.asset.SealedSecret;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/** The hook secret in its envelope: what was sealed opens byte for byte, and a foreign shape refuses. */
class AesGcmBuildHookCipherTest {

    private final AesGcmBuildHookCipher cipher = new AesGcmBuildHookCipher(new byte[32]);

    @Test
    void aSecretRoundTripsWithoutAppearingInTheCiphertext() {
        String secret = "s3cr3t-with-unicode-密钥-and-symbols-!@#";
        SealedSecret sealed = cipher.seal(secret);

        assertEquals(secret, cipher.open(sealed));
        Assertions.assertFalse(sealed.ciphertext().contains(secret), "the envelope is ciphertext, not an encoded copy");
    }

    @Test
    void oneThatIsNotAnEnvelopeShapeIsRefusedRatherThanMisread() {
        assertThrows(IllegalStateException.class, () -> cipher.open(new SealedSecret("not-ours", 1)));
    }
}
