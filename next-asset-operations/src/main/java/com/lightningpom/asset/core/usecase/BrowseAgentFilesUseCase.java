package com.lightningpom.asset.core.usecase;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentNotFoundException;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.port.FileBrowseGateway;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.protocol.FileEntry;
import java.util.List;

/**
 * Reads the file roots, a directory listing or a text preview from one agent (M15-6).
 *
 * <p>Authorization is {@code READ_FILES} checked before the agent is read, and the agent must belong to the
 * caller's tenant. The gateway only names roots the agent configured; this use case never turns a caller's
 * path into a local one, and there is no write method to misuse.
 */
public final class BrowseAgentFilesUseCase {

    public static final Action ACTION = Action.READ_FILES;

    private final AgentStore agents;
    private final FileBrowseGateway gateway;

    public BrowseAgentFilesUseCase(AgentStore agents, FileBrowseGateway gateway) {
        this.agents = agents;
        this.gateway = gateway;
    }

    public List<FileEntry> roots(Principal caller, TenantId tenant, AgentId agentId) {
        return gateway.roots(agent(caller, tenant, agentId));
    }

    public FileBrowseGateway.Listing list(
            Principal caller, TenantId tenant, AgentId agentId, String rootId, String path, int limit) {
        return gateway.list(agent(caller, tenant, agentId), rootId, path, limit);
    }

    public FileBrowseGateway.Text readText(
            Principal caller, TenantId tenant, AgentId agentId, String rootId, String path, long offset, int limit) {
        return gateway.readText(agent(caller, tenant, agentId), rootId, path, offset, limit);
    }

    private AgentRecord agent(Principal caller, TenantId tenant, AgentId agentId) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        RoleBasedAuthorizer.requireRow(caller, ACTION, ResourceType.AGENT, tenant, agentId.value(), null);
        return agents.findById(tenant, agentId)
                .orElseThrow(() -> new AgentNotFoundException("no such agent in this tenant"));
    }
}
