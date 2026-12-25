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

import static com.lightningpom.core.port.AgentSessionTaskStore.TaskMetadata;
import static com.lightningpom.core.port.AgentSessionTaskStore.Type;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.credential.CredentialKeyring;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class AesGcmAgentSessionTaskCipherTest {

    @Test
    void ciphertextIsBoundToItsTaskMetadata() {
        byte[] key = new byte[32];
        for (int i = 0; i < key.length; i++) {
            key[i] = (byte) i;
        }
        AesGcmAgentSessionTaskCipher cipher =
                new AesGcmAgentSessionTaskCipher(new CredentialKeyring(Map.of(1, key), 1));
        UUID id = UUID.randomUUID();
        TaskMetadata metadata =
                new TaskMetadata(id, TenantId.STANDALONE, AgentId.random(), Type.DISPATCH, "session-1", 3);
        var sealed = cipher.seal(metadata, "secret argv");

        assertEquals("secret argv", cipher.open(metadata, sealed));
        TaskMetadata otherGeneration =
                new TaskMetadata(id, metadata.tenant(), metadata.agent(), metadata.type(), metadata.sessionId(), 4);
        assertThrows(IllegalStateException.class, () -> cipher.open(otherGeneration, sealed));
    }
}
