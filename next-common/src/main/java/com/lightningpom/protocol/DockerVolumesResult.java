package com.lightningpom.protocol;

import java.util.List;
import java.util.Objects;

/** The volumes the engine knows about. */
public record DockerVolumesResult(String requestId, List<Volume> volumes, boolean truncated) {

    /** The shape every peer sent before the ceiling existed: nothing was cut. */
    public DockerVolumesResult(String requestId, List<Volume> volumes) {
        this(requestId, volumes, false);
    }

    public DockerVolumesResult {
        Objects.requireNonNull(requestId, "requestId");
        volumes = List.copyOf(volumes);
    }

    public record Volume(String name, String driver, String mountpoint) {

        public Volume {
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(driver, "driver");
            Objects.requireNonNull(mountpoint, "mountpoint");
        }
    }
}
