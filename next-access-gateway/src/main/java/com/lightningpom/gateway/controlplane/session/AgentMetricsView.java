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
package com.lightningpom.gateway.controlplane.session;

import com.lightningpom.core.TenantId;
import com.lightningpom.protocol.NodeMetrics;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.UUID;
import java.util.function.ToDoubleFunction;

/** Snapshot reads over the live authenticated sessions: resource rows and aggregate gauges. */
final class AgentMetricsView {

    private final AgentSessionHandler handler;

    AgentMetricsView(AgentSessionHandler handler) {
        this.handler = handler;
    }

    /**
     * The latest sample per requested agent in one tenant. An agent with no sample is absent from the list; the
     * resource predicate turns that absence into UNKNOWN rather than a fabricated zero.
     */
    public List<AgentResource> agentResources(TenantId tenant, List<UUID> agentIds) {
        Set<UUID> wanted = new HashSet<>(agentIds);
        return handler.byAgent.values().stream()
                .filter(AgentSession::isAuthenticated)
                .filter(session -> session.agent().tenant().equals(tenant))
                .filter(session -> wanted.contains(session.agent().id().value()))
                .map(session -> {
                    NodeMetrics metrics = session.latestMetrics();
                    return metrics == null
                            ? null
                            : new AgentResource(
                                    session.agent().id().value(),
                                    metrics.sampledAt(),
                                    metrics.cpuPercent(),
                                    metrics.memoryTotalBytes() == 0
                                            ? 0
                                            : (double) metrics.memoryUsedBytes() / metrics.memoryTotalBytes(),
                                    metrics.diskTotalBytes() == 0
                                            ? 0
                                            : (double) metrics.diskUsedBytes() / metrics.diskTotalBytes(),
                                    metrics.load1(),
                                    metrics.processCount());
                })
                .filter(Objects::nonNull)
                .toList();
    }

    /** The average CPU across sessions that have a sample; NaN when none has one, never zero. */
    public double averageCpuPercent() {
        return average(NodeMetrics::cpuPercent);
    }

    public double averageMemoryUsedRatio() {
        return average(metrics -> metrics.memoryTotalBytes() == 0
                ? Double.NaN
                : (double) metrics.memoryUsedBytes() / metrics.memoryTotalBytes());
    }

    public double averageDiskUsedRatio() {
        return average(metrics -> metrics.diskTotalBytes() == 0
                ? Double.NaN
                : (double) metrics.diskUsedBytes() / metrics.diskTotalBytes());
    }

    public double averageLoad1() {
        return average(NodeMetrics::load1);
    }

    public double averageProcessCount() {
        return average(metrics -> metrics.processCount());
    }

    /** How many connected sessions have ever sent a sample; the gauges above are NaN while this is zero. */
    public long metricsSamples() {
        return handler.byAgent.values().stream()
                .map(AgentSession::latestMetrics)
                .filter(Objects::nonNull)
                .count();
    }

    private double average(ToDoubleFunction<NodeMetrics> field) {
        OptionalDouble value = handler.byAgent.values().stream()
                .map(AgentSession::latestMetrics)
                .filter(Objects::nonNull)
                .mapToDouble(field)
                .filter(Double::isFinite)
                .average();
        return value.orElse(Double.NaN);
    }
}
