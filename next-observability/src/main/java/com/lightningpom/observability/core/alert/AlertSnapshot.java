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
package com.lightningpom.observability.core.alert;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.build.BuildReleaseBatch;
import com.lightningpom.core.build.BuildRun;
import com.lightningpom.core.port.TransferLedger;
import com.lightningpom.core.service.ServiceRuntime;
import com.lightningpom.observability.client.BuildConfig;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * The facts one evaluation reads. {@code complete} is false when a bounded scan hit its cap: a missing target
 * may then be missing because the window ended, not because the condition cleared. The service runtime rows are
 * the population for {@code SERVICE_FAILED}; a deleted definition removes its row, so absence is a clean read.
 */
public record AlertSnapshot(
        TenantId tenant,
        Instant now,
        List<AgentRecord> agents,
        List<TransferLedger.RecentTransfer> transfers,
        boolean transfersComplete,
        List<BuildConfig> configs,
        List<BuildRun> runs,
        boolean runsComplete,
        List<BuildReleaseBatch> releases,
        boolean releasesComplete,
        List<AgentResource> resources,
        List<ServiceRuntime> services,
        boolean servicesComplete) {

    /**
     * The constructor the older callers use: no host sample was read, so the resource predicate reports UNKNOWN
     * for every agent rather than FALSE.
     */
    public AlertSnapshot(
            TenantId tenant,
            Instant now,
            List<AgentRecord> agents,
            List<TransferLedger.RecentTransfer> transfers,
            boolean transfersComplete,
            List<BuildConfig> configs,
            List<BuildRun> runs,
            boolean runsComplete,
            List<BuildReleaseBatch> releases,
            boolean releasesComplete) {
        this(
                tenant,
                now,
                agents,
                transfers,
                transfersComplete,
                configs,
                runs,
                runsComplete,
                releases,
                releasesComplete,
                List.of(),
                List.of(),
                true);
    }

    /** The constructor older callers use: no service runtime was read. */
    public AlertSnapshot(
            TenantId tenant,
            Instant now,
            List<AgentRecord> agents,
            List<TransferLedger.RecentTransfer> transfers,
            boolean transfersComplete,
            List<BuildConfig> configs,
            List<BuildRun> runs,
            boolean runsComplete,
            List<BuildReleaseBatch> releases,
            boolean releasesComplete,
            List<AgentResource> resources) {
        this(
                tenant,
                now,
                agents,
                transfers,
                transfersComplete,
                configs,
                runs,
                runsComplete,
                releases,
                releasesComplete,
                resources,
                List.of(),
                true);
    }

    public AlertSnapshot {
        agents = List.copyOf(agents);
        transfers = List.copyOf(transfers);
        configs = List.copyOf(configs);
        runs = List.copyOf(runs);
        releases = List.copyOf(releases);
        resources = List.copyOf(resources);
        services = List.copyOf(services);
    }

    /**
     * One agent's latest host sample. Absence from {@link #resources} is "nobody reported", which the resource
     * predicate turns into UNKNOWN, not "zero usage".
     */
    public record AgentResource(
            UUID agentId,
            Instant sampledAt,
            double cpuPercent,
            double memoryUsedRatio,
            double diskUsedRatio,
            double load1,
            int processCount) {
        public AgentResource {
            if (agentId == null || sampledAt == null) {
                throw new IllegalArgumentException("a sample needs an agent and a time");
            }
            if (cpuPercent < 0 || memoryUsedRatio < 0 || diskUsedRatio < 0 || load1 < 0) {
                throw new IllegalArgumentException("resource numbers cannot be negative");
            }
        }
    }

    /** Whether absence from this snapshot means "the condition is false" for one rule type. */
    public boolean completeFor(AlertRuleType type) {
        return switch (type) {
            case AGENT_STALE -> true;
            case TRANSFER_STALLED, TRANSFER_FAILED -> transfersComplete;
            case BUILD_FAILED -> runsComplete;
            case RELEASE_FAILED_OR_PARTIAL -> releasesComplete;
            case AGENT_RESOURCE -> true;
            case SERVICE_FAILED, SERVICE_UNHEALTHY -> servicesComplete;
        };
    }
}
