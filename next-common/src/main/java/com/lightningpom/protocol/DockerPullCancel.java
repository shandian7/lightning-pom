package com.lightningpom.protocol;

import java.util.Objects;

/**
 * Tells one agent to stop a pull whose waiter the control plane has already given up on.
 *
 * <p>Without it a pull abandoned after fifteen minutes keeps downloading on a customer machine and keeps
 * emitting progress frames nobody reads. The request id is the control plane's own, the same one the request
 * carried; an agent that has already finished or never started that id ignores the frame, which is why the
 * answer is "stop if you are still doing it" rather than an error.
 */
public record DockerPullCancel(String requestId) {

    public DockerPullCancel {
        Objects.requireNonNull(requestId, "requestId");
        if (requestId.isBlank()) {
            throw new IllegalArgumentException("requestId must not be blank");
        }
    }
}
