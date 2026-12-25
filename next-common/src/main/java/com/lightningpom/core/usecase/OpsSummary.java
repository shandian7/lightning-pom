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
package com.lightningpom.core.usecase;

import java.util.List;

/**
 * Every count is scoped to the tenant the caller stands in, never to "the platform": this is a report an
 * operator reads about the box they are administering, not a global inventory the delivery has refused to
 * build at every other route.
 *
 * <p>{@code auditGaps} is the one number here the chain could never produce: command rows this instance
 * failed to append after the command already ran on the machine. The event and the chain head rolled back
 * together, so sequence numbers stayed contiguous and every integrity check still reports zero gaps. It is
 * instance-local and cumulative since startup; a cluster needs every instance's number, and a restart resets
 * it. The WARN emitted at the loss is the operator's only per-event evidence.
 *
 * <p>Every number is a count at the instant the caller passed in {@code now}; the page stores nothing.
 *
 * <p>The 17 flat components are grouped into counts, transfers and flags; old accessors delegate.
 */
@SuppressWarnings("PMD.ExcessiveParameterList")
public record OpsSummary(OpsSummaryCounts counts, OpsSummaryTransfers transfers, OpsSummaryFlags statusFlags) {

    public OpsSummary(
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
                new OpsSummaryCounts(
                        members,
                        activeOwners,
                        cannotSignIn,
                        owingPasswordChange,
                        agents,
                        revokedAgents,
                        staleAgents,
                        neverSeenAgents,
                        heartbeatStaleAgents),
                new OpsSummaryTransfers(
                        inFlightTransfers,
                        cancelRequestedTransfers,
                        stalledInFlightTransfers,
                        expiredAbortInstructions,
                        auditGaps),
                new OpsSummaryFlags(complete, judged, flags));
    }

    public int members() {
        return counts.members();
    }

    public int activeOwners() {
        return counts.activeOwners();
    }

    public int cannotSignIn() {
        return counts.cannotSignIn();
    }

    public int owingPasswordChange() {
        return counts.owingPasswordChange();
    }

    public int agents() {
        return counts.agents();
    }

    public int revokedAgents() {
        return counts.revokedAgents();
    }

    public int staleAgents() {
        return counts.staleAgents();
    }

    public int neverSeenAgents() {
        return counts.neverSeenAgents();
    }

    public int heartbeatStaleAgents() {
        return counts.heartbeatStaleAgents();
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
