package com.lightningpom.gateway.controlplane.crypto;

import com.lightningpom.controlplane.crypto.AesGcmBox;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.credential.CredentialKeyring;
import com.lightningpom.core.port.AgentSessionTaskCipher;
import com.lightningpom.core.port.AgentSessionTaskStore.TaskMetadata;
import com.lightningpom.session.FrameCodec;
import java.nio.charset.StandardCharsets;

/** AES-GCM task envelopes whose associated data is the immutable cluster route. */
public final class AesGcmAgentSessionTaskCipher implements AgentSessionTaskCipher {

    private final AesGcmBox box;

    public AesGcmAgentSessionTaskCipher(CredentialKeyring keys) {
        this.box = new AesGcmBox(keys, "agent session task");
    }

    @Override
    public SealedSecret seal(TaskMetadata metadata, String plaintext) {
        if (plaintext == null || plaintext.length() > FrameCodec.MAX_FRAME_CHARS) {
            throw new IllegalArgumentException("agent session task payload exceeds the protocol bound");
        }
        return box.seal(plaintext.getBytes(StandardCharsets.UTF_8), aad(metadata));
    }

    @Override
    public String open(TaskMetadata metadata, SealedSecret sealed) {
        byte[] plain = box.openBytes(sealed, aad(metadata));
        if (plain.length > FrameCodec.MAX_FRAME_CHARS) {
            throw new IllegalStateException("stored agent session task exceeds the protocol bound");
        }
        return new String(plain, StandardCharsets.UTF_8);
    }

    private static byte[] aad(TaskMetadata metadata) {
        return String.join(
                        "|",
                        metadata.id().toString(),
                        metadata.tenant().toString(),
                        metadata.agent().toString(),
                        metadata.type().name(),
                        metadata.sessionId(),
                        Long.toString(metadata.generation()))
                .getBytes(StandardCharsets.UTF_8);
    }
}
