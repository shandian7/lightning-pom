package com.lightningpom.protocol;

import java.util.Objects;

/**
 * Tells one agent to stop following one container's logs.
 *
 * <p>The request id is the control plane's own, the same one the open frame carried. An agent that has already
 * closed that stream - because the snapshot finished or the container stopped - ignores the frame: the answer
 * may already be on its way, and "stop if you are still doing it" is not an error.
 */
public record DockerLogCancel(String requestId) {

    public DockerLogCancel {
        Objects.requireNonNull(requestId, "requestId");
        if (requestId.isBlank()) {
            throw new IllegalArgumentException("requestId must not be blank");
        }
    }
}
