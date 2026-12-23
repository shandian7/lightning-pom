package com.lightningpom.protocol;

import java.util.Objects;

/** Frame 71: the agent accepted or refused one definition version. */
public record ServiceDefinitionAck(String requestId, String serviceId, long version, boolean accepted, String reason) {

    public ServiceDefinitionAck {
        Objects.requireNonNull(requestId, "requestId");
        if (requestId.isBlank()) {
            throw new IllegalArgumentException("requestId must not be blank");
        }
        WireText.requireWellFormed(requestId, "requestId");
        Objects.requireNonNull(serviceId, "serviceId");
        if (version < 1) {
            throw new IllegalArgumentException("version must be positive");
        }
        if (accepted && reason != null) {
            throw new IllegalArgumentException("an accepted definition carries no refusal reason");
        }
        if (!accepted) {
            if (reason == null || reason.isBlank()) {
                throw new IllegalArgumentException("a refusal names a reason");
            }
            if (reason.isBlank()) {
                throw new IllegalArgumentException("a refusal names a reason");
            }
            WireText.requireWellFormed(reason, "reason");
        }
    }
}
