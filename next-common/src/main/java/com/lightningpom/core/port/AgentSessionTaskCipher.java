package com.lightningpom.core.port;

import com.lightningpom.core.asset.SealedSecret;

/** Encrypts task payloads and binds them to their immutable routing metadata. */
public interface AgentSessionTaskCipher {

    SealedSecret seal(AgentSessionTaskStore.TaskMetadata metadata, String plaintext);

    String open(AgentSessionTaskStore.TaskMetadata metadata, SealedSecret sealed);
}
