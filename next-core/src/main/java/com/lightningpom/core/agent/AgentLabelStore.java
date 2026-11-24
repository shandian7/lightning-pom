package com.lightningpom.core.agent;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.security.ResolvedScope;
import java.util.List;

/** Machine labels, keyed by (tenant, agent, key). */
public interface AgentLabelStore {

    List<AgentLabel> list(TenantId tenant, AgentId agentId);

    /**
     * Every label of the tenant visible to a caller's row scope, used by the fleet filter; bounded by the
     * number of labelled machines. Labels belong to agents and carry no owner column, so the scope key is
     * {@code agent_id} under the AGENT resource - the same shape as {@code AgentStore.page}: SELF contributes
     * nothing, CUSTOM ids are agent ids.
     */
    List<AgentLabel> listAll(TenantId tenant, ResolvedScope scope, String callerId);

    void save(AgentLabel label);

    boolean delete(TenantId tenant, AgentId agentId, String key);
}
