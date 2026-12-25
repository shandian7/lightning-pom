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
package com.lightningpom.platform.infra.standalone.abort;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.port.RunningCommandStore;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The standalone delivery's mirror. A single map is honest here for a reason the abort inbox cannot claim:
 * the rows are a snapshot of the machine's own report, recomputed on every beat, so a restart that forgets
 * them is corrected by the next beat rather than leaving an operator with a story that no longer matches
 * anything. Nothing reads them after a restart that could be wrong about the present.
 */
public final class InMemoryRunningCommandStore implements RunningCommandStore {

    private final Map<String, Running> rows = new ConcurrentHashMap<>();

    @Override
    public void report(TenantId tenant, AgentId agent, List<String> commandIds, Instant at) {
        // Removal is conditional on the value that was tested, the same shape collect uses: removeIf decides
        // by key, so a beat that lands between the test and the removal would delete a row the newer beat
        // just computed in.
        for (Map.Entry<String, Running> row : rows.entrySet()) {
            Running seen = row.getValue();
            if (seen.tenant().equals(tenant) && seen.agent().equals(agent) && !commandIds.contains(seen.commandId())) {
                rows.remove(row.getKey(), seen);
            }
        }
        for (String commandId : commandIds) {
            // compute keeps firstReportedAt across refreshes in one atomic step, which is the whole
            // reason the row carries two timestamps rather than one. A read-then-put here would let two
            // concurrent reports for the same command both see the old row and race to overwrite it.
            rows.compute(
                    key(tenant, commandId),
                    (_, existing) -> existing == null
                            ? new Running(tenant, agent, commandId, at, at)
                            : new Running(tenant, agent, commandId, existing.firstReportedAt(), at));
        }
    }

    @Override
    public List<Running> list(TenantId tenant, AgentId agent, int limit) {
        List<Running> page = rows.values().stream()
                .filter(row -> row.tenant().equals(tenant) && row.agent().equals(agent))
                .sorted(Comparator.comparing(Running::firstReportedAt).thenComparing(Running::commandId))
                .toList();
        return List.copyOf(page.subList(0, Math.min(limit, page.size())));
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

    private static String key(TenantId tenant, String commandId) {
        return tenant + "/" + commandId;
    }
}
