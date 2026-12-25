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
import com.lightningpom.core.port.DockerListing;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.usecase.ChangeSwarmServiceUseCase;
import com.lightningpom.core.usecase.ListSwarmNodesUseCase;
import com.lightningpom.core.usecase.ListSwarmServicesUseCase;
import com.lightningpom.core.usecase.ListSwarmTasksUseCase;
import com.lightningpom.core.usecase.OpenSwarmLogsUseCase;
import com.lightningpom.core.usecase.UpsertSwarmServiceUseCase;
import com.lightningpom.protocol.SwarmLogTarget;
import com.lightningpom.protocol.SwarmNodesResult;
import com.lightningpom.protocol.SwarmServiceAction;
import com.lightningpom.protocol.SwarmServicesResult;
import com.lightningpom.protocol.SwarmTasksResult;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Clock;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyEmitter;

/**
 * The Swarm cluster behind one machine, as that machine's engine describes it.
 *
 * <p>Three list GETs are one path per list, the same shape the Docker lists use: a caller that asked for nodes
 * should not have to read a discriminator to know what came back.
 *
 * <p>The cluster belongs to the manager, so a machine that is not one answers with a refusal that says so -
 * the platform keeps no copy of the cluster and cannot know before asking. That refusal has its own status
 * and its own code, because the operator's next step is to pick the manager rather than to retry here.
 *
 * <p>The body keeps the array shape every client already reads; the fact that the machine stopped early
 * travels in a header, because a truncated list that looked complete would be a lie the UI cannot detect.
 *
 * <p>Reads are not audited: nothing here changes a machine.
 */
@RestController
@RequestMapping("/api/v1/agents/{agentId}/docker/swarm")
public class SwarmController {

    /** The same header the Docker lists use: a list that stopped early must say so. */
    public static final String TRUNCATED_HEADER = "X-LightningPom-Truncated";

    private final ListSwarmNodesUseCase nodes;
    private final ListSwarmServicesUseCase services;
    private final ListSwarmTasksUseCase tasks;
    private final ChangeSwarmServiceUseCase change;
    private final UpsertSwarmServiceUseCase upsert;
    private final OpenSwarmLogsUseCase logs;

    private final Clock clock;

    public SwarmController(
            ListSwarmNodesUseCase nodes,
            ListSwarmServicesUseCase services,
            ListSwarmTasksUseCase tasks,
            ChangeSwarmServiceUseCase change,
            UpsertSwarmServiceUseCase upsert,
            OpenSwarmLogsUseCase logs,
            Clock clock) {
        this.nodes = nodes;
        this.services = services;
        this.tasks = tasks;
        this.change = change;
        this.upsert = upsert;
        this.logs = logs;
        this.clock = clock;
    }

    @GetMapping("/nodes")
    public ResponseEntity<List<NodeView>> nodes(
            @AuthenticationPrincipal Principal caller, @PathVariable String agentId) {
        DockerListing<SwarmNodesResult.Node> listing = nodes.list(caller, caller.tenant(), AgentId.parse(agentId));
        return DockerListingResponses.ok(
                listing,
                listing.items().stream()
                        .map(row -> new NodeView(
                                row.id(), row.name(), row.address(), row.state(), row.role(), row.availability()))
                        .toList());
    }

    @GetMapping("/services")
    public ResponseEntity<List<ServiceView>> services(
            @AuthenticationPrincipal Principal caller, @PathVariable String agentId) {
        DockerListing<SwarmServicesResult.Service> listing =
                services.list(caller, caller.tenant(), AgentId.parse(agentId));
        return DockerListingResponses.ok(
                listing,
                listing.items().stream()
                        .map(row -> new ServiceView(
                                row.id(),
                                row.name(),
                                row.image(),
                                row.mode(),
                                row.replicas(),
                                row.spec(),
                                row.version()))
                        .toList());
    }

    @GetMapping("/tasks")
    public ResponseEntity<List<TaskView>> tasks(
            @AuthenticationPrincipal Principal caller, @PathVariable String agentId) {
        DockerListing<SwarmTasksResult.Task> listing = tasks.list(caller, caller.tenant(), AgentId.parse(agentId));
        return DockerListingResponses.ok(
                listing,
                listing.items().stream()
                        .map(row -> new TaskView(
                                row.id(), row.name(), row.serviceId(), row.nodeId(), row.desiredState(), row.state()))
                        .toList());
    }

    /**
     * Removes one service. The body's {@code confirmName} must equal the service's name as the engine reports
     * it: a direct API caller who skipped the console still has to name the service they mean to delete.
     */
    @PostMapping("/services/{serviceId}/remove")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void remove(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String agentId,
            @PathVariable String serviceId,
            @RequestBody RemoveRequest body) {
        change.change(
                caller,
                caller.tenant(),
                AgentId.parse(agentId),
                SwarmServiceAction.REMOVE,
                serviceId,
                body.confirmName(),
                null,
                0L,
                clock.instant());
    }

    /**
     * Replaces the image one service runs. {@code version} is the engine version the service was read at; the
     * engine refuses the change if somebody edited it in between.
     */
    @PostMapping("/services/{serviceId}/image")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void updateImage(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String agentId,
            @PathVariable String serviceId,
            @RequestBody ImageRequest body) {
        change.change(
                caller,
                caller.tenant(),
                AgentId.parse(agentId),
                SwarmServiceAction.IMAGE_UPDATE,
                serviceId,
                null,
                body.image(),
                body.version(),
                clock.instant());
    }

    /**
     * Creates a whole service from the spec. The engine assigns the id; the answer carries it so the caller can
     * read the new service back. There is no confirm echo here: creating a service is not destructive to an
     * existing object, and the two-level action already gates who may do it.
     */
    @PostMapping("/services")
    public ResponseEntity<ServiceUpsertedView> create(
            @AuthenticationPrincipal Principal caller, @PathVariable String agentId, @RequestBody UpsertRequest body) {
        String id =
                upsert.upsert(caller, caller.tenant(), AgentId.parse(agentId), body.spec(), null, 0L, clock.instant());
        return ResponseEntity.status(HttpStatus.CREATED).body(new ServiceUpsertedView(id, true));
    }

    /**
     * Rewrites a whole service at the engine version it was read at. A concurrent edit makes the engine refuse
     * with {@code SWARM_REJECTED} rather than silently overwriting it.
     */
    @PutMapping("/services/{serviceId}")
    public ResponseEntity<ServiceUpsertedView> update(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String agentId,
            @PathVariable String serviceId,
            @RequestBody UpsertRequest body) {
        String id = upsert.upsert(
                caller,
                caller.tenant(),
                AgentId.parse(agentId),
                body.spec(),
                serviceId,
                body.version(),
                clock.instant());
        return ResponseEntity.ok(new ServiceUpsertedView(id, false));
    }

    /** Follows one service's log; the task sibling writes the same NDJSON stream shape. */
    @GetMapping(value = "/services/{serviceId}/logs", produces = DockerController.LOGS_MEDIA_TYPE)
    public ResponseBodyEmitter serviceLogs(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String agentId,
            @PathVariable String serviceId,
            @RequestParam(defaultValue = "200") int tail,
            @RequestParam(defaultValue = "false") boolean follow,
            HttpServletResponse response) {
        return DockerLogResponses.swarm(
                logs, caller, agentId, SwarmLogTarget.SERVICE, serviceId, tail, follow, response);
    }

    /** One replica's own output instead of the service's fan-out. */
    @GetMapping(value = "/tasks/{taskId}/logs", produces = DockerController.LOGS_MEDIA_TYPE)
    public ResponseBodyEmitter taskLogs(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String agentId,
            @PathVariable String taskId,
            @RequestParam(defaultValue = "200") int tail,
            @RequestParam(defaultValue = "false") boolean follow,
            HttpServletResponse response) {
        return DockerLogResponses.swarm(logs, caller, agentId, SwarmLogTarget.TASK, taskId, tail, follow, response);
    }

    /**
     * The row an operator reads, plus the whole spec and engine version so the edit drawer can change one
     * service without dropping the field groups it does not show. Both trailing fields are null from an agent
     * that predates the readback.
     */
    /** The removal echo: the operator names the service they are about to delete. */
    /** The new image and the engine version it was chosen against. */
    /**
     * The whole spec for a create or rewrite. {@code version} is ignored on create and required on update; the
     * spec record itself validates every field group before the frame is sent.
     */
    /** The id the engine now owns, and whether this was a create. */
    /** Initialising a cluster needs an explicit acknowledgement; the addresses are optional engine hints. */
    /** Joining needs the token and at least one manager address, plus an explicit acknowledgement. */
    /** Leaving needs the swarm-id echo and an explicit force flag. */
    /** Removing a node needs the operator's echo of the node id. */
}
