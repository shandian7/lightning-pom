package com.lightningpom.protocol;

import java.util.Objects;

/**
 * Asks the agent for one Swarm list.
 *
 * <p>{@code requestId} is the control plane's correlation handle, not a Swarm id: several actors may read the
 * same machine at once and the answers have to land on the right waiter.
 *
 * <p>The request asks a question only the engine can answer. Whether this machine is a Swarm manager is not
 * carried here - the engine decides that, and the answer is either the list or a failure saying why there is
 * none.
 */
public record SwarmListRequest(String requestId, SwarmResource resource) {

    public SwarmListRequest {
        Objects.requireNonNull(requestId, "requestId");
        Objects.requireNonNull(resource, "resource");
        if (requestId.isBlank()) {
            throw new IllegalArgumentException("requestId must not be blank");
        }
    }
}
