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
package com.lightningpom.core.port;

import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.protocol.SwarmClusterActionArgs;
import com.lightningpom.protocol.SwarmLogTarget;
import com.lightningpom.protocol.SwarmNodesResult;
import com.lightningpom.protocol.SwarmServiceAction;
import com.lightningpom.protocol.SwarmServiceSpec;
import com.lightningpom.protocol.SwarmServicesResult;
import com.lightningpom.protocol.SwarmTasksResult;

/**
 * How the control plane reads Swarm state off a machine.
 *
 * <p>Three methods rather than one generic {@code list(resource)}: each answer has its own record, and a
 * caller that asked for nodes should not be able to receive tasks because it passed the wrong string. The wire
 * has one request frame carrying the resource; that flattening stops here.
 *
 * <p>No method writes the audit chain: a read is not an event somebody caused.
 *
 * <p>Every method throws {@link AgentUnreachableException} when the machine has no live session, {@link
 * DockerRejectedException} with {@code NOT_SUPPORTED} when the agent never advertised {@code docker.swarm} - so
 * no frame was sent - and {@link DockerRejectedException} with {@code SWARM_UNAVAILABLE} or {@code
 * SWARM_REJECTED} when the engine answered that it cannot serve the question.
 */
public interface DockerSwarmGateway {

    DockerListing<SwarmNodesResult.Node> nodes(AgentRecord agent);

    DockerListing<SwarmServicesResult.Service> services(AgentRecord agent);

    DockerListing<SwarmTasksResult.Task> tasks(AgentRecord agent);

    /**
     * Changes one existing service on the machine's cluster. A write, so the caller records it; the gateway
     * only carries the request and its answer. The bounds and the action's argument shape are the wire
     * record's; this method is where they are applied with the request id it mints.
     *
     * @throws AgentUnreachableException when the machine has no live session
     * @throws DockerRejectedException with {@code NOT_SUPPORTED} when the agent never advertised {@code
     *     docker.swarm} - so no frame was sent - or the engine refused the change
     */
    void changeService(
            AgentRecord agent,
            SwarmServiceAction action,
            String serviceId,
            String confirmName,
            String image,
            long version);

    /**
     * Creates or rewrites one service from its whole spec. A write, so the caller records it; the gateway
     * only carries the request and its answer.
     *
     * @return the engine's id for the service (assigned on create, the given id on update)
     * @throws AgentUnreachableException when the machine has no live session
     * @throws DockerRejectedException with {@code NOT_SUPPORTED} when the agent never advertised {@code
     *     docker.swarm} - so no frame was sent - or the engine refused the upsert
     */
    String upsertService(AgentRecord agent, SwarmServiceSpec spec, String serviceId, long version);

    /**
     * Runs one cluster-scoped action on the machine's own Swarm: init, join, leave, remove a node, or change a
     * node's availability or role. A write, so the caller records it; the gateway only carries the request and
     * its answer.
     *
     * @throws AgentUnreachableException when the machine has no live session
     * @throws DockerRejectedException with {@code NOT_SUPPORTED} when the agent never advertised {@code
     *     docker.swarm} - so no frame was sent - or when the engine refused the action
     */
    void changeCluster(AgentRecord agent, SwarmServiceAction action, SwarmClusterActionArgs args);

    /**
     * Opens one service's or task's log stream on the machine's manager. A read, so the caller records nothing;
     * the gateway only carries the request and its stream. The handle is closed by the caller when it stops
     * reading, which sends the cancel frame.
     *
     * @throws AgentUnreachableException when the machine has no live session
     * @throws DockerRejectedException with {@code NOT_SUPPORTED} when the agent never advertised {@code
     *     docker.swarm} - so no frame was sent - or with {@code SWARM_UNAVAILABLE}/{@code SWARM_REJECTED} when the
     *     engine could not answer
     */
    DockerLogStream openLogs(
            AgentRecord agent,
            SwarmLogTarget target,
            String targetId,
            int tail,
            boolean follow,
            DockerLogListener listener);
}
