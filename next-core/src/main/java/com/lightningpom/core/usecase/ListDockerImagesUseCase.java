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
import com.lightningpom.protocol.DockerImagesResult;

/** The images stored on one machine; tags are the engine's own strings. */
public final class ListDockerImagesUseCase {

    public static final Action ACTION = Action.READ_DOCKER;

    private final AgentStore agents;
    private final DockerGateway gateways;

    public ListDockerImagesUseCase(AgentStore agents, DockerGateway gateways) {
        this.agents = agents;
        this.gateways = gateways;
    }

    public DockerListing<DockerImagesResult.Image> list(Principal caller, TenantId tenant, AgentId agent) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        RoleBasedAuthorizer.requireRow(caller, ACTION, ResourceType.AGENT, tenant, agent.value(), null);
        return gateways.images(DockerReadScope.resolve(agents, tenant, agent));
    }
}
