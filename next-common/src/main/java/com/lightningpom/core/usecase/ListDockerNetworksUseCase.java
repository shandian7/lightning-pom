package com.lightningpom.core.usecase;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.port.DockerGateway;
import com.lightningpom.core.port.DockerListing;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.protocol.DockerNetworksResult;

/** The networks the engine on one machine knows about. */
public final class ListDockerNetworksUseCase {

    public static final Action ACTION = Action.READ_DOCKER;

    private final AgentStore agents;
    private final DockerGateway gateways;

    public ListDockerNetworksUseCase(AgentStore agents, DockerGateway gateways) {
        this.agents = agents;
        this.gateways = gateways;
    }

    public DockerListing<DockerNetworksResult.Network> list(Principal caller, TenantId tenant, AgentId agent) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        RoleBasedAuthorizer.requireRow(caller, ACTION, ResourceType.AGENT, tenant, agent.value(), null);
        return gateways.networks(DockerReadScope.resolve(agents, tenant, agent));
    }
}
