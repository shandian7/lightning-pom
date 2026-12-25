/*
 * Copyright 2026 LightningPom contributors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.lightningpom.gateway.controlplane.controller;

import com.fasterxml.jackson.annotation.JsonUnwrapped;
import com.lightningpom.gateway.controlplane.api.groups.OpsControllerViewGroups.OpsViewAgents;
import com.lightningpom.gateway.controlplane.api.groups.OpsControllerViewGroups.OpsViewFlags;
import com.lightningpom.gateway.controlplane.api.groups.OpsControllerViewGroups.OpsViewSummary;
import com.lightningpom.gateway.controlplane.api.groups.OpsControllerViewGroups.OpsViewTransfers;
import java.util.List;

/**
 * {@code auditGaps} counts command results this instance ran but could not append to the chain. The
 * rollback took the sequence number and the head with it, so a chain integrity check reports zero gaps -
 * this number is the only place the loss is visible. Like {@code expiredAbortInstructions} it is
 * instance-local and resets on restart; a monitor behind a load balancer must read every instance.
 */
@SuppressWarnings("PMD.ExcessiveParameterList")
public record OpsView(
        long staleMinutes,
        @JsonUnwrapped OpsViewSummary summary,
        @JsonUnwrapped OpsViewAgents agentGroup,
        @JsonUnwrapped OpsViewTransfers transfers,
        @JsonUnwrapped OpsViewFlags statusFlags) {
    public OpsView(
            long staleMinutes,
            int members,
            int activeOwners,
            int cannotSignIn,
            int owingPasswordChange,
            int agents,
            int revokedAgents,
            int staleAgents,
            int neverSeenAgents,
            int heartbeatStaleAgents,
            int inFlightTransfers,
            int cancelRequestedTransfers,
            int stalledInFlightTransfers,
            int expiredAbortInstructions,
            long auditGaps,
            boolean complete,
            boolean judged,
            List<String> flags) {
        this(
                staleMinutes,
                new OpsViewSummary(members, activeOwners, cannotSignIn, owingPasswordChange),
                new OpsViewAgents(agents, revokedAgents, staleAgents, neverSeenAgents, heartbeatStaleAgents),
                new OpsViewTransfers(
                        inFlightTransfers,
                        cancelRequestedTransfers,
                        stalledInFlightTransfers,
                        expiredAbortInstructions,
                        auditGaps),
                new OpsViewFlags(complete, judged, flags));
    }

    public int members() {
        return summary.members();
    }

    public int activeOwners() {
        return summary.activeOwners();
    }

    public int cannotSignIn() {
        return summary.cannotSignIn();
    }

    public int owingPasswordChange() {
        return summary.owingPasswordChange();
    }

    public int agents() {
        return agentGroup.agents();
    }

    public int revokedAgents() {
        return agentGroup.revokedAgents();
    }

    public int staleAgents() {
        return agentGroup.staleAgents();
    }

    public int neverSeenAgents() {
        return agentGroup.neverSeenAgents();
    }

    public int heartbeatStaleAgents() {
        return agentGroup.heartbeatStaleAgents();
    }

    public int inFlightTransfers() {
        return transfers.inFlightTransfers();
    }

    public int cancelRequestedTransfers() {
        return transfers.cancelRequestedTransfers();
    }

    public int stalledInFlightTransfers() {
        return transfers.stalledInFlightTransfers();
    }

    public int expiredAbortInstructions() {
        return transfers.expiredAbortInstructions();
    }

    public long auditGaps() {
        return transfers.auditGaps();
    }

    public boolean complete() {
        return statusFlags.complete();
    }

    public boolean judged() {
        return statusFlags.judged();
    }

    public List<String> flags() {
        return statusFlags.flags();
    }
}
