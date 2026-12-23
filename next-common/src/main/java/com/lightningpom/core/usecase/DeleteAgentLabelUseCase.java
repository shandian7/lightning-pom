package com.lightningpom.core.usecase;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentLabelStore;
import com.lightningpom.core.agent.AgentNotFoundException;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleBasedAuthorizer;

/** Forgetting one label. The agent row must still belong to the caller's tenant. */
public final class DeleteAgentLabelUseCase {

    public static final Action ACTION = Action.MANAGE_AGENT_LABELS;

    private final AgentStore agents;
    private final AgentLabelStore labels;

    public DeleteAgentLabelUseCase(AgentStore agents, AgentLabelStore labels) {
        this.agents = agents;
        this.labels = labels;
    }

    public void delete(Principal caller, TenantId tenant, AgentId agentId, String key) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        RoleBasedAuthorizer.requireRow(caller, ACTION, ResourceType.AGENT, tenant, agentId.value(), null);
        agents.findById(tenant, agentId).orElseThrow(() -> new AgentNotFoundException("no such agent in this tenant"));
        labels.delete(tenant, agentId, key);
    }
}
