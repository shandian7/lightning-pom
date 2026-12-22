package com.lightningpom.protocol;

import java.util.Objects;

/**
 * Agent's Ed25519 signature over {@code sessionId || nonce}. Binding the session id stops one
 * session's answer from being used to hijack another.
 */
public record ChallengeAnswer(String sessionId, OpaqueBytes signature) {
    public ChallengeAnswer {
        Objects.requireNonNull(sessionId, "sessionId");
        Objects.requireNonNull(signature, "signature");
    }
}
