package com.lightningpom.protocol;

import java.util.Objects;

/**
 * Server reply to {@link Hello}. {@code credentialId} names the enrolled key the agent must keep
 * using; a re-binding of a different key requires a fresh enrollment code.
 */
public record HelloAck(
        ProtocolVersion agreedVersion, String sessionId, String credentialId, long heartbeatIntervalMillis) {
    public HelloAck {
        Objects.requireNonNull(agreedVersion, "agreedVersion");
        Objects.requireNonNull(sessionId, "sessionId");
        Objects.requireNonNull(credentialId, "credentialId");
    }
}
