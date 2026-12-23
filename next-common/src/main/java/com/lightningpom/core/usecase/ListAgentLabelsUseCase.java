package com.lightningpom.core.usecase;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentLabel;
import com.lightningpom.core.agent.AgentLabelStore;
import com.lightningpom.core.agent.AgentNotFoundException;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResolvedScope;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import java.util.List;

/** Reading labels: the fleet filter reads all of them, a machine card reads its own. */
public final class ListAgentLabelsUseCase {

    public static final Action ACTION = Action.READ_AGENTS;

    private final AgentStore agents;
    private final AgentLabelStore labels;

    public ListAgentLabelsUseCase(AgentStore agents, AgentLabelStore labels) {
        this.agents = agents;
        this.labels = labels;
    }

    public List<AgentLabel> all(Principal caller, TenantId tenant) {
        ResolvedScope scope = RoleBasedAuthorizer.requireRows(caller, ACTION, ResourceType.AGENT, tenant);
        return labels.listAll(tenant, scope, caller.id());
    }

    public List<AgentLabel> of(Principal caller, TenantId tenant, AgentId agentId) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        RoleBasedAuthorizer.requireRow(caller, ACTION, ResourceType.AGENT, tenant, agentId.value(), null);
        agents.findById(tenant, agentId).orElseThrow(() -> new AgentNotFoundException("no such agent in this tenant"));
        return labels.list(tenant, agentId);
    }
}
