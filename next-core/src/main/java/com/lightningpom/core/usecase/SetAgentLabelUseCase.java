package com.lightningpom.core.usecase;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentLabel;
import com.lightningpom.core.agent.AgentLabelStore;
import com.lightningpom.core.agent.AgentNotFoundException;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import java.time.Instant;

/** Recording one label on one machine; the value is metadata and is not an audit detail. */
public final class SetAgentLabelUseCase {

    public static final Action ACTION = Action.MANAGE_AGENT_LABELS;

    private final AgentStore agents;
    private final AgentLabelStore labels;

    public SetAgentLabelUseCase(AgentStore agents, AgentLabelStore labels) {
        this.agents = agents;
        this.labels = labels;
    }

    public AgentLabel set(Principal caller, TenantId tenant, AgentId agentId, String key, String value, Instant now) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        RoleBasedAuthorizer.requireRow(caller, ACTION, ResourceType.AGENT, tenant, agentId.value(), null);
        agents.findById(tenant, agentId).orElseThrow(() -> new AgentNotFoundException("no such agent in this tenant"));
        AgentLabel label = new AgentLabel(tenant, agentId, key, value, now);
        labels.save(label);
        return label;
    }
}
