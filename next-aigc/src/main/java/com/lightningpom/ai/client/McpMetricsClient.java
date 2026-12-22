package com.lightningpom.ai.client;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.observation.MetricStep;
import com.lightningpom.core.security.Principal;
import java.time.Instant;
import java.util.Map;

/**
 * The agent's metric history, as the observability service owns it.
 */
public interface McpMetricsClient {

    /** The metric points of one agent over a window, at the requested step. */
    Map<String, Object> readHistory(
            Principal caller, TenantId tenant, AgentId agentId, Instant from, Instant to, MetricStep step, Instant now);
}
