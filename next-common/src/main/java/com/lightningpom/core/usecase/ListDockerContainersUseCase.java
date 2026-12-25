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
