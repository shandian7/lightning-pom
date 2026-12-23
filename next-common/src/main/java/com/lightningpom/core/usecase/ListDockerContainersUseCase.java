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
import com.lightningpom.protocol.DockerContainersResult;

/**
 * What one machine is running, and what it stopped but kept.
 *
 * <p>Reads are not audited: nothing here changes a machine, and a chain that recorded every glance at a
 * container list would bury the events someone caused.
 */
public final class ListDockerContainersUseCase {

    public static final Action ACTION = Action.READ_DOCKER;

    private final AgentStore agents;
    private final DockerGateway gateways;

    public ListDockerContainersUseCase(AgentStore agents, DockerGateway gateways) {
        this.agents = agents;
        this.gateways = gateways;
    }

    public DockerListing<DockerContainersResult.Container> list(Principal caller, TenantId tenant, AgentId agent) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        RoleBasedAuthorizer.requireRow(caller, ACTION, ResourceType.AGENT, tenant, agent.value(), null);
        return gateways.containers(DockerReadScope.resolve(agents, tenant, agent));
    }
}
