package com.lightningpom.protocol;

import java.util.Objects;

/** Frame 73: the supervisor accepted a desired-state action, or refused it with a reason. */
public record ServiceActionResult(String requestId, String serviceId, boolean accepted, Long pid, String reason) {

    public ServiceActionResult {
        Objects.requireNonNull(requestId, "requestId");
        if (requestId.isBlank()) {
            throw new IllegalArgumentException("requestId must not be blank");
        }
        WireText.requireWellFormed(requestId, "requestId");
        Objects.requireNonNull(serviceId, "serviceId");
        if (pid != null && pid < 1) {
            throw new IllegalArgumentException("pid must be positive when present");
        }
        if (accepted && reason != null) {
            throw new IllegalArgumentException("an accepted action carries no refusal reason");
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
