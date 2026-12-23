package com.lightningpom.protocol;

import java.util.List;

/**
 * Periodic liveness report. {@code runningCommands} lets the control plane reconcile commands whose
 * result frame was lost without assuming the outcome. {@code completedTransfers} lets it reconcile pushes
 * the agent has published but whose terminal frame never reached a living driver: the row still claims
 * {@code IN_FLIGHT} while the file is already whole on the machine (T158, {@code the public API contract}).
 * Both lists default to empty so a peer that predates a field reports nothing rather than failing the frame.
 */
public record Heartbeat(
        long uptimeMillis,
        ProtocolVersion agentProtocolVersion,
        List<String> runningCommands,
        List<String> completedTransfers) {

    public Heartbeat {
        runningCommands = runningCommands == null ? List.of() : List.copyOf(runningCommands);
        completedTransfers = completedTransfers == null ? List.of() : List.copyOf(completedTransfers);
    }
}
