package com.lightningpom.protocol;

import java.util.List;
import java.util.Objects;

/**
 * One machine's Swarm tasks, as the engine described them.
 *
 * <p>A task is one running copy of a service. The row says which service it belongs to, which node carries it
 * and where it is going - the three facts an operator asks for when a service is not running the way it should.
 */
public record SwarmTasksResult(String requestId, List<Task> tasks, boolean truncated) {

    /** The shape every peer sent before the ceiling existed: nothing was cut. */
    public SwarmTasksResult(String requestId, List<Task> tasks) {
        this(requestId, tasks, false);
    }

    public SwarmTasksResult {
        Objects.requireNonNull(requestId, "requestId");
        tasks = List.copyOf(tasks);
    }

    /**
     * One row.
     *
     * @param desiredState what the scheduler wants this task to be
     * @param state where it actually is; the two differ exactly when something is wrong
     */
    public record Task(String id, String name, String serviceId, String nodeId, String desiredState, String state) {

        public Task {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(serviceId, "serviceId");
            Objects.requireNonNull(nodeId, "nodeId");
            Objects.requireNonNull(desiredState, "desiredState");
            Objects.requireNonNull(state, "state");
        }
    }
}
