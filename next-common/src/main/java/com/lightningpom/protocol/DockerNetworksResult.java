package com.lightningpom.protocol;

import java.util.List;
import java.util.Objects;

/** The networks the engine knows about. */
public record DockerNetworksResult(String requestId, List<Network> networks, boolean truncated) {

    /** The shape every peer sent before the ceiling existed: nothing was cut. */
    public DockerNetworksResult(String requestId, List<Network> networks) {
        this(requestId, networks, false);
    }

    public DockerNetworksResult {
        Objects.requireNonNull(requestId, "requestId");
        networks = List.copyOf(networks);
    }

    public record Network(String id, String name, String driver, String scope) {

        public Network {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(driver, "driver");
            Objects.requireNonNull(scope, "scope");
        }
    }
}
