package com.lightningpom.gateway.controlplane.api.groups;

import java.util.List;

public final class OpsControllerViewGroups {

    private OpsControllerViewGroups() {}

    public record OpsViewSummary(int members, int activeOwners, int cannotSignIn, int owingPasswordChange) {}

    public record OpsViewAgents(
            int agents, int revokedAgents, int staleAgents, int neverSeenAgents, int heartbeatStaleAgents) {}

    public record OpsViewTransfers(
            int inFlightTransfers,
            int cancelRequestedTransfers,
            int stalledInFlightTransfers,
            int expiredAbortInstructions,
            long auditGaps) {}

    public record OpsViewFlags(boolean complete, boolean judged, List<String> flags) {}
}
