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
