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
package com.lightningpom.asset.controlplane.controller;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.usecase.ChangeSwarmClusterUseCase;
import com.lightningpom.protocol.SwarmClusterActionArgs;
import com.lightningpom.protocol.SwarmServiceAction;
import java.time.Clock;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Cluster membership and node lifecycle for one Swarm manager, split from {@link SwarmController} so the
 * read/service routes and the machine-changing routes stay separate routers. Routes, confirmations and status
 * codes are unchanged.
 */
@RestController
@RequestMapping("/api/v1/agents/{agentId}/docker/swarm")
public class SwarmClusterController {

    private final ChangeSwarmClusterUseCase cluster;
    private final Clock clock;

    public SwarmClusterController(ChangeSwarmClusterUseCase cluster, Clock clock) {
        this.cluster = cluster;
        this.clock = clock;
    }

    /**
     * Turns this machine into the first manager of a new cluster. {@code confirmInit} must be true: creating a
     * cluster on a machine is a lifecycle change, not a side effect of an ordinary request. The operator's
     * confirmation is checked here and again by the wire record, not against a name the platform would have to
     * invent - there is no cluster yet to echo.
     */
    @PostMapping("/init")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void init(
            @AuthenticationPrincipal Principal caller, @PathVariable String agentId, @RequestBody InitRequest body) {
        cluster.change(
                caller,
                caller.tenant(),
                AgentId.parse(agentId),
                SwarmServiceAction.INIT,
                SwarmClusterActionArgs.init(body.listenAddr(), body.advertiseAddr(), body.force(), body.confirmInit()),
                clock.instant());
    }

    /**
     * Joins this machine to an existing cluster. The token is a credential: it travels to the engine and never
     * into the chain. {@code confirmJoin} must be true because joining changes who this machine belongs to.
     */
    @PostMapping("/join")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void join(
            @AuthenticationPrincipal Principal caller, @PathVariable String agentId, @RequestBody JoinRequest body) {
        cluster.change(
                caller,
                caller.tenant(),
                AgentId.parse(agentId),
                SwarmServiceAction.JOIN,
                SwarmClusterActionArgs.join(
                        body.remoteAddrs(),
                        body.joinToken(),
                        body.listenAddr(),
                        body.advertiseAddr(),
                        body.confirmJoin()),
                clock.instant());
    }

    /**
     * Makes this machine leave its cluster. {@code confirmSwarmId} must equal the engine's current swarm id and
     * {@code force} must be explicit; both are checked by the agent next to the engine.
     */
    @PostMapping("/leave")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void leave(
            @AuthenticationPrincipal Principal caller, @PathVariable String agentId, @RequestBody LeaveRequest body) {
        cluster.change(
                caller,
                caller.tenant(),
                AgentId.parse(agentId),
                SwarmServiceAction.LEAVE,
                SwarmClusterActionArgs.leave(body.confirmSwarmId(), body.force()),
                clock.instant());
    }

    /** Removes one node. The echo names the node the operator means to take out. */
    @PostMapping("/nodes/{nodeId}/remove")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void removeNode(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String agentId,
            @PathVariable String nodeId,
            @RequestBody NodeRemoveRequest body) {
        cluster.change(
                caller,
                caller.tenant(),
                AgentId.parse(agentId),
                SwarmServiceAction.REMOVE_NODE,
                SwarmClusterActionArgs.removeNode(nodeId, body.confirmNodeId()),
                clock.instant());
    }

    /**
     * Changes one node's availability or role. No echo here: the node id is the address of the change, and the
     * engine refuses an id it does not hold.
     */
    @PutMapping("/nodes/{nodeId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void updateNode(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String agentId,
            @PathVariable String nodeId,
            @RequestBody NodeUpdateRequest body) {
        cluster.change(
                caller,
                caller.tenant(),
                AgentId.parse(agentId),
                SwarmServiceAction.UPDATE_NODE,
                SwarmClusterActionArgs.updateNode(nodeId, body.availability(), body.role()),
                clock.instant());
    }
}
