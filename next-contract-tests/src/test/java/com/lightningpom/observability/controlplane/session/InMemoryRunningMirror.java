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
package com.lightningpom.observability.controlplane.session;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.port.RunningCommandStore;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A copy of the standalone mirror for control-plane tests, which do not have that module on their classpath.
 * It exists so a beat can be mirrored without a database; the rules themselves are pinned by the shared
 * conformance suite against both production adapters.
 */
final class InMemoryRunningMirror implements RunningCommandStore {

    private final Map<String, Running> rows = new ConcurrentHashMap<>();

    @Override
    public void report(TenantId tenant, AgentId agent, List<String> commandIds, Instant at) {
        rows.entrySet()
                .removeIf(row -> row.getValue().tenant().equals(tenant)
                        && row.getValue().agent().equals(agent)
                        && !commandIds.contains(row.getValue().commandId()));
        for (String commandId : commandIds) {
            Running existing = rows.get(tenant + "/" + commandId);
            rows.put(
                    tenant + "/" + commandId,
                    new Running(tenant, agent, commandId, existing == null ? at : existing.firstReportedAt(), at));
        }
    }

    @Override
    public List<Running> list(TenantId tenant, AgentId agent, int limit) {
        return rows.values().stream()
                .filter(row -> row.tenant().equals(tenant) && row.agent().equals(agent))
                .limit(limit)
                .toList();
    }

    @Override
    public int collect(Instant now, Duration keep) {
        Instant cutoff = now.minus(keep);
        int dropped = 0;
        for (Map.Entry<String, Running> row : rows.entrySet()) {
            if (row.getValue().reportedAt().isBefore(cutoff) && rows.remove(row.getKey(), row.getValue())) {
                dropped++;
            }
        }
        return dropped;
    }
}
