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
