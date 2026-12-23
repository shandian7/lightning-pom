package com.lightningpom.asset.core.usecase;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;

/**
 * The lookup every Docker read shares. Kept out of the use cases so all four refuse an unknown or revoked
 * machine with the same words, and so none of them has to be the one the other three import from.
 */
final class DockerReadScope {

    private DockerReadScope() {}

    static AgentRecord resolve(AgentStore agents, TenantId tenant, AgentId agent) {
        return AgentScope.requireActive(agents, tenant, agent);
    }
}
