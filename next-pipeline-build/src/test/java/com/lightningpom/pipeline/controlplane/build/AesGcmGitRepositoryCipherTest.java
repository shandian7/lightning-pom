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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.build.GitCredentials;
import org.junit.jupiter.api.Test;

/** The envelope round trip: what was sealed opens to the same credential, and a foreign shape refuses. */
class AesGcmGitRepositoryCipherTest {

    private final AesGcmGitRepositoryCipher cipher = new AesGcmGitRepositoryCipher(new byte[32]);

    @Test
    void aPasswordCredentialRoundTrips() {
        SealedSecret sealed = cipher.seal(new GitCredentials("ops", "hunter2", null));
        GitCredentials opened = cipher.open(sealed);
        assertEquals("ops", opened.username());
        assertEquals("hunter2", opened.password());
        assertNull(opened.privateKey());
    }

    @Test
    void aPrivateKeyCredentialRoundTrips() {
        SealedSecret sealed = cipher.seal(new GitCredentials("ops", null, "key material"));
        GitCredentials opened = cipher.open(sealed);
        assertNull(opened.password());
        assertEquals("key material", opened.privateKey());
    }

    @Test
    void oneThatIsNotAnEnvelopeShapeIsRefusedRatherThanMisread() {
        assertThrows(IllegalStateException.class, () -> cipher.open(new SealedSecret("not-ours", 1)));
    }
}
