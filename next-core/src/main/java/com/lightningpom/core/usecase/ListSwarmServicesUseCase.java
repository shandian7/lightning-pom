package com.lightningpom.core.usecase;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.port.DockerListing;
import com.lightningpom.core.port.DockerSwarmGateway;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.protocol.SwarmServicesResult;

/**
 * The services the cluster runs, as the manager's engine describes them.
 *
 * <p>Reads are not audited: nothing here changes a machine, and a chain that recorded every glance at a
 * cluster would bury the events somebody caused.
 *
 * <p>The action is {@link Action#READ_DOCKER}, not a new one: this is the same read of the same machine's
 * runtime that the container list is. Whether this machine is a manager is the engine's answer, not a
 * permission - a role that may read Docker may read the cluster too.
 */
public final class ListSwarmServicesUseCase {

    public static final Action ACTION = Action.READ_DOCKER;

    private final AgentStore agents;
    private final DockerSwarmGateway gateways;

    public ListSwarmServicesUseCase(AgentStore agents, DockerSwarmGateway gateways) {
        this.agents = agents;
        this.gateways = gateways;
    }

    public DockerListing<SwarmServicesResult.Service> list(Principal caller, TenantId tenant, AgentId agent) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        RoleBasedAuthorizer.requireRow(caller, ACTION, ResourceType.AGENT, tenant, agent.value(), null);
        return gateways.services(DockerReadScope.resolve(agents, tenant, agent));
    }
}
