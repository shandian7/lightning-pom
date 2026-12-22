package com.lightningpom.protocol;

import java.util.Objects;

/**
 * Nonce the server issues for the agent to sign. Single use and deadline bound: an captured
 * answer cannot be replayed later.
 */
public record Challenge(String sessionId, OpaqueBytes nonce, long expiresAtEpochSecond) {
    public Challenge {
        Objects.requireNonNull(sessionId, "sessionId");
        Objects.requireNonNull(nonce, "nonce");
    }
}
