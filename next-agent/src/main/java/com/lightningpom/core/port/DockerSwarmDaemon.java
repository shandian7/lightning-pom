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

import com.lightningpom.protocol.SwarmClusterActionArgs;
import com.lightningpom.protocol.SwarmLogTarget;
import com.lightningpom.protocol.SwarmNodesResult;
import com.lightningpom.protocol.SwarmServiceAction;
import com.lightningpom.protocol.SwarmServiceSpec;
import com.lightningpom.protocol.SwarmServicesResult;
import com.lightningpom.protocol.SwarmTasksResult;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * The Swarm cluster the machine's Docker engine belongs to, as the engine itself describes it.
 *
 * <p>A separate port from {@link DockerDaemon} because the question is different: the containers are this
 * machine's, while the cluster is the engine's, and only a manager can answer for it. The engine decides that -
 * the platform keeps no copy of the cluster, and it cannot know before asking.
 *
 * <p>Every method throws {@link DockerSwarmException} when the engine cannot answer: {@link
 * DockerSwarmException.Reason#UNAVAILABLE} when this machine is not a manager, has not joined a swarm, or the
 * engine cannot be reached, and {@link DockerSwarmException.Reason#REJECTED} when the engine refused the
 * question itself.
 */
public interface DockerSwarmDaemon {

    /** The cluster's nodes, including the manager's own. */
    List<SwarmNodesResult.Node> swarmNodes();

    /** The services the cluster runs. */
    List<SwarmServicesResult.Service> swarmServices();

    /** The tasks the cluster is running right now. */
    List<SwarmTasksResult.Task> swarmTasks();

    /**
     * Changes one existing service. A write, so the caller records it; the daemon only carries out the engine
     * call and checks what only the engine can confirm.
     *
     * <p>For {@link SwarmServiceAction#REMOVE} the daemon must read the service first and refuse unless {@code
     * confirmName} equals the name the engine reports: the server-side echo decision. The comparison happens
     * here, next to the engine, rather than against a name the platform might have cached. For {@link
     * SwarmServiceAction#IMAGE_UPDATE} it passes {@code version} to the engine as the optimistic-concurrency
     * token, so a concurrent edit is refused by the engine rather than silently overwritten.
     *
     * @throws DockerSwarmException with {@code UNAVAILABLE} when this machine is not a manager, {@code REJECTED}
     *     when the engine refused - including a confirm-name mismatch or a stale version
     */
    void changeService(SwarmServiceAction action, String serviceId, String confirmName, String image, long version);

    /**
     * Creates a service from the whole spec, or rewrites one at the version it was read at.
     *
     * <p>{@code serviceId == null} means create and the engine assigns the id; otherwise the daemon passes
     * {@code version} to the engine so a concurrent edit is refused rather than overwritten. The id the engine
     * assigned on create is returned so the caller can read the new service back.
     *
     * @return the engine's id for the service (assigned on create, the given id on update)
     * @throws DockerSwarmException with {@code REJECTED} when the engine refused - including a stale version -
     *     and {@code UNAVAILABLE} when this machine cannot answer Swarm questions
     */
    String upsertService(SwarmServiceSpec spec, String serviceId, long version);

    /**
     * Runs one cluster-scoped action against the engine this machine talks to: {@code INIT}, {@code JOIN},
     * {@code LEAVE}, {@code REMOVE_NODE} or {@code UPDATE_NODE}.
     *
     * <p>The daemon owns the two checks only the engine can answer: {@code LEAVE} compares the echoed swarm id
     * with the engine's current one, and {@code REMOVE_NODE} refuses an id the node list does not hold. A
     * refusal is {@link DockerSwarmException} with {@code REJECTED}; a machine whose engine cannot answer at
     * all is {@code UNAVAILABLE}.
     *
     * @throws DockerSwarmException with {@code REJECTED} when the engine refused - including an echo that did
     *     not match - and {@code UNAVAILABLE} when this machine cannot answer Swarm questions
     */
    void changeCluster(SwarmServiceAction action, SwarmClusterActionArgs args);

    /**
     * Streams one service's or task's logs, blocking until the snapshot ends or a followed stream is cancelled.
     *
     * <p>The engine call is the manager's own log endpoint; a target the engine cannot serve is
     * {@code UNAVAILABLE} when this machine is not a manager and {@code REJECTED} when the engine refused.
     * {@code cancelled} is polled by the stream's watcher, the same way the container log path stops a followed
     * stream.
     */
    void logs(
            SwarmLogTarget target,
            String targetId,
            int tail,
            boolean follow,
            Consumer<DockerDaemon.LogChunk> chunks,
            BooleanSupplier cancelled);
}
