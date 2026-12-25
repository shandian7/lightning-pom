/*
 * Copyright 2026 LightningPom contributors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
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
 * Reads the file roots, a directory listing or a text preview from one agent.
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
