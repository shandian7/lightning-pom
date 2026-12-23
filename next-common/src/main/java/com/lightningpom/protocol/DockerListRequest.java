package com.lightningpom.protocol;

import java.util.Objects;

/**
 * Asks the agent for one Docker list.
 *
 * <p>{@code requestId} is the control plane's correlation handle, not a Docker id: several actors may read
 * the same machine at once and the answers have to land on the right waiter.
 */
public record DockerListRequest(String requestId, DockerResource resource) {

    public DockerListRequest {
        Objects.requireNonNull(requestId, "requestId");
        Objects.requireNonNull(resource, "resource");
        if (requestId.isBlank()) {
            throw new IllegalArgumentException("requestId must not be blank");
        }
    }
}
