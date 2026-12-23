package com.lightningpom.observability.core.alert;

import com.lightningpom.core.TenantId;
import java.util.List;
import java.util.UUID;

/** The latest host sample per agent, or none when that agent has never reported. */
@FunctionalInterface
public interface AgentResourceSource {
    List<AlertSnapshot.AgentResource> samples(TenantId tenant, List<UUID> agentIds);

    static AgentResourceSource none() {
        return (tenant, agentIds) -> List.of();
    }
}
