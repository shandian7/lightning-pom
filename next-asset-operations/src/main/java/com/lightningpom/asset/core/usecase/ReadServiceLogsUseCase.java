package com.lightningpom.asset.core.usecase;

import com.lightningpom.asset.core.service.ServiceDefinition;
import com.lightningpom.asset.core.service.ServiceDefinitionStore;
import com.lightningpom.asset.core.service.ServiceNotFoundException;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.port.ServiceGateway;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.core.service.ServiceLogTail;
import com.lightningpom.protocol.ServiceLogRequest;
import java.util.UUID;

/**
 * Reads the newest lines of one service's output (M14-4). Logs are a fact about a machine, so the read reuses
 * {@link Action#READ_AGENTS}; the tail is bounded here and again on the frame, and the agent's answer says whether
 * older lines exist. The read is not audited: stdout/stderr never enter the chain (M14 Q13).
 */
public final class ReadServiceLogsUseCase {

    public static final Action ACTION = Action.READ_AGENTS;

    private final ServiceDefinitionStore definitions;
    private final AgentStore agents;
    private final ServiceGateway gateway;

    public ReadServiceLogsUseCase(ServiceDefinitionStore definitions, AgentStore agents, ServiceGateway gateway) {
        this.definitions = definitions;
        this.agents = agents;
        this.gateway = gateway;
    }

    public ServiceLogTail read(Principal caller, TenantId tenant, UUID id, int tailLines) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        if (tailLines < 1 || tailLines > ServiceLogRequest.MAX_TAIL_LINES) {
            throw new IllegalArgumentException("tail must be between 1 and " + ServiceLogRequest.MAX_TAIL_LINES);
        }
        ServiceDefinition definition =
                definitions.find(tenant, id).orElseThrow(() -> new ServiceNotFoundException("no such service"));
        AgentRecord agent = agents.findById(tenant, new AgentId(definition.agentId()))
                .orElseThrow(() -> new ServiceNotFoundException("no such service"));
        return gateway.tailLogs(agent, id.toString(), tailLines);
    }
}
