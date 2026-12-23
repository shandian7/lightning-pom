package com.lightningpom.observability.client;

import com.lightningpom.core.TenantId;
import com.lightningpom.observability.core.alert.AlertSnapshot.AgentResource;
import java.util.List;
import java.util.UUID;

/**
 * The agent session broker, as the observability service sees it.
 *
 * <p>The sessions live in the access-gateway service; the observability service only asks for the latest
 * host sample per agent, and only for the agents an alert is about.
 */
public interface AgentSessionHandler {

    /** The latest host sample of each named agent; an agent that never reported is simply absent. */
    List<AgentResource> agentResources(TenantId tenant, List<UUID> agentIds);
}
