package com.lightningpom.protocol;

import java.util.Objects;

/**
 * The engine accepted a service create or rewrite.
 *
 * <p>It carries the id the engine assigned on create and whether this was a create, so a caller that made a
 * new service can read it back. The new state is not here: a create returns only an id and an update returns
 * nothing at all in the engine's own API, so the platform cannot know the new version from the answer - a
 * caller that needs it reads the service list, the same way a shell says nothing about a process's later state.
 */
public record SwarmServiceUpsertResult(String requestId, String serviceId, boolean created) {

    public SwarmServiceUpsertResult {
        Objects.requireNonNull(requestId, "requestId");
        Objects.requireNonNull(serviceId, "serviceId");
    }
}
