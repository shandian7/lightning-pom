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

import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.port.TransferLedger;
import java.time.Instant;
import java.util.List;

/** The agent and transfer count loops behind {@link ReadOpsSummaryUseCase}'s single fleet read. */
final class FleetTally {

    private FleetTally() {}

    static AgentTally agents(List<AgentRecord> agents, Instant staleBefore) {
        int revoked = 0;
        int stale = 0;
        int neverSeen = 0;
        int heartbeatStale = 0;
        // Revoked machines are counted rather than skipped: the page reports what is there, and a retired
        // agent that keeps a last-seen date is the documented shape of that field. The two new buckets are
        // disjoint from revoked by construction: a machine that was retired before it ever spoke is retired,
        // not never-seen; its silence is already explained by the revocation.
        for (AgentRecord agent : agents) {
            if (agent.isRevoked()) {
                revoked++;
            }
            if (agent.lastSeenAt().isBefore(staleBefore)) {
                stale++;
            }
            if (isNeverSeen(agent)) {
                // Enrollment stamps both fields with the same instant; a machine whose last-seen never
                // moved past it has never heartbeated at all.
                neverSeen++;
            } else if (isHeartbeatStale(agent, staleBefore)) {
                heartbeatStale++;
            }
        }
        return new AgentTally(revoked, stale, neverSeen, heartbeatStale);
    }

    private static boolean isNeverSeen(AgentRecord agent) {
        return !agent.isRevoked() && agent.lastSeenAt().equals(agent.enrolledAt());
    }

    private static boolean isHeartbeatStale(AgentRecord agent, Instant staleBefore) {
        return !agent.isRevoked()
                && !agent.lastSeenAt().equals(agent.enrolledAt())
                && agent.lastSeenAt().isBefore(staleBefore);
    }

    static TransferTally transfers(
            TenantId tenant, TransferLedger ledger, List<AgentRecord> agents, Instant staleBefore, int window) {
        List<TransferLedger.AgentWindow> windows = ledger.recentForAgents(
                tenant, agents.stream().map(AgentRecord::id).toList(), window);
        boolean complete =
                windows.stream().allMatch(agentWindow -> agentWindow.rows().size() < window);
        List<TransferLedger.RecentTransfer> inFlight = windows.stream()
                .flatMap(agentWindow -> agentWindow.rows().stream())
                .filter(recent -> recent.transfer().state() == TransferLedger.State.IN_FLIGHT)
                .toList();
        int cancelRequested = (int) inFlight.stream()
                .filter(TransferLedger.RecentTransfer::cancelRequested)
                .count();
        // progressAt, not updatedAt: a cancel touches the row, and an abandoned transfer is still stalled.
        int stalled = (int) inFlight.stream()
                .filter(recent -> recent.transfer().progressAt().isBefore(staleBefore))
                .count();
        return new TransferTally(inFlight.size(), cancelRequested, stalled, complete);
    }

    record AgentTally(int revoked, int stale, int neverSeen, int heartbeatStale) {}

    record TransferTally(int inFlight, int cancelRequested, int stalled, boolean complete) {}
}
