package com.lightningpom.protocol;

import java.util.Objects;

/**
 * The engine accepted the action.
 *
 * <p>It says the request was carried out, not what the container looks like now: a caller that needs the
 * new state reads the container list, the same way a shell says nothing about a process's output.
 */
public record DockerActionResult(String requestId, DockerContainerAction action, String containerId) {

    public DockerActionResult {
        Objects.requireNonNull(requestId, "requestId");
        Objects.requireNonNull(action, "action");
        Objects.requireNonNull(containerId, "containerId");
    }
}
