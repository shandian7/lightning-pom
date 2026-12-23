package com.lightningpom.protocol;

import java.util.Objects;

/**
 * The engine accepted one Swarm action.
 *
 * <p>The same shape {@link DockerActionResult} has, for the same reason: it says the request was carried out,
 * not what the cluster looks like now. A caller that wants the new image or the new node state reads the list
 * back, the way a shell says nothing about a process's later state. The action and its target come back so a
 * late answer can be matched to the request that is still waiting, not accepted as somebody else's.
 *
 * <p>A service action answers the {@link #serviceId}; a node action answers the {@link #nodeId}; the three
 * swarm-level actions ({@code INIT}, {@code JOIN}, {@code LEAVE}) have no object to name and answer neither.
 * That rule is the constructor's, so a mismatched answer fails at the edge instead of being correlated by a
 * caller that has to guess which field to read.
 */
public record SwarmServiceActionResult(String requestId, SwarmServiceAction action, String serviceId, String nodeId) {

    /** The shape the service actions shipped with. */
    public SwarmServiceActionResult(String requestId, SwarmServiceAction action, String serviceId) {
        this(requestId, action, serviceId, null);
    }

    public SwarmServiceActionResult {
        Objects.requireNonNull(requestId, "requestId");
        Objects.requireNonNull(action, "action");
        if (action.isCluster()) {
            if (serviceId != null) {
                throw new IllegalArgumentException("a cluster action answers no serviceId");
            }
            if (action == SwarmServiceAction.REMOVE_NODE || action == SwarmServiceAction.UPDATE_NODE) {
                Objects.requireNonNull(nodeId, "nodeId");
            } else if (nodeId != null) {
                throw new IllegalArgumentException(action + " names no node");
            }
        } else {
            Objects.requireNonNull(serviceId, "serviceId");
            if (nodeId != null) {
                throw new IllegalArgumentException("a service action answers no nodeId");
            }
        }
    }
}
