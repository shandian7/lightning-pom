package com.lightningpom.protocol;

import java.util.List;
import java.util.Objects;

/**
 * One machine's containers, as the engine described them.
 *
 * <p>The fields are the ones an operator acts on. Environment variables, mounts and the raw inspect
 * document are deliberately absent: a listing that carries them would make a read face the easiest way
 * to pull secrets off a machine, and the container reads never need them.
 */
public record DockerContainersResult(String requestId, List<Container> containers, boolean truncated) {

    /** The shape every peer sent before the ceiling existed: nothing was cut. */
    public DockerContainersResult(String requestId, List<Container> containers) {
        this(requestId, containers, false);
    }

    public DockerContainersResult {
        Objects.requireNonNull(requestId, "requestId");
        containers = List.copyOf(containers);
    }

    /** One row. {@code name} is the engine's first name without the leading slash. */
    public record Container(String id, String name, String image, String state, String status) {

        public Container {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(image, "image");
            Objects.requireNonNull(state, "state");
            Objects.requireNonNull(status, "status");
        }
    }
}
