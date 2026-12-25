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
import com.lightningpom.core.port.DockerLogListener;
import com.lightningpom.core.port.DockerLogStream;
import com.lightningpom.core.port.DockerSwarmGateway;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.protocol.SwarmLogOpen;
import com.lightningpom.protocol.SwarmLogTarget;
import java.util.Objects;

/**
 * Opens one service's or task's log stream on one machine, for a caller who may read Docker there.
 *
 * <p>This is a read, so it takes {@link Action#READ_DOCKER} and writes no audit event: watching a workload's
 * output is not an event somebody caused on the machine, the same reason a container list is not audited.
 *
 * <p>The bounds are checked before the machine is resolved, because they are the request's own shape and an
 * operator who typed a bad id should not be told "agent unreachable" by a machine that was never asked. The wire
 * record repeats the checks where it is built; this is the earlier refusal, not a substitute.
 *
 * <p>The method returns a handle immediately: a followed stream has no natural deadline, so the caller stops it,
 * the machine ends it, or the session closes it. A snapshot ends on its own and is bounded by the gateway.
 */
public final class OpenSwarmLogsUseCase {

    public static final Action ACTION = Action.READ_DOCKER;

    private final AgentStore agents;
    private final DockerSwarmGateway gateways;

    public OpenSwarmLogsUseCase(AgentStore agents, DockerSwarmGateway gateways) {
        this.agents = agents;
        this.gateways = gateways;
    }

    /**
     * @param tail how many of the newest lines the snapshot carries; {@code follow} keeps the stream open after
     *     that snapshot
     * @throws IllegalArgumentException when the target id or the tail is outside its bounds
     * @throws NullPointerException when the listener is null
     * @throws com.lightningpom.core.security.AuthorizationException when the caller may not read Docker in this
     *     tenant
     * @throws com.lightningpom.core.port.AgentUnreachableException when the tenant has no such agent, or it was
     *     revoked
     * @throws com.lightningpom.core.port.DockerRejectedException with {@code NOT_SUPPORTED} when the agent never
     *     advertised {@code docker.swarm}
     */
    public DockerLogStream open(
            Principal caller,
            TenantId tenant,
            AgentId agentId,
            SwarmLogTarget target,
            String targetId,
            int tail,
            boolean follow,
            DockerLogListener listener) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        RoleBasedAuthorizer.requireRow(caller, ACTION, ResourceType.AGENT, tenant, agentId.value(), null);
        Objects.requireNonNull(target, "target");
        SwarmLogOpen.requireTargetId(target, targetId);
        SwarmLogOpen.requireTail(tail);
        Objects.requireNonNull(listener, "listener");
        return gateways.openLogs(
                DockerReadScope.resolve(agents, tenant, agentId), target, targetId, tail, follow, listener);
    }
}
