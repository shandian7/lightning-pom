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
package com.lightningpom.gateway.internal;

import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.docker.DockerRegistryCredentials;
import com.lightningpom.core.port.DockerGateway;
import com.lightningpom.core.port.DockerListing;
import com.lightningpom.core.port.DockerLogListener;
import com.lightningpom.core.port.DockerLogStream;
import com.lightningpom.core.port.DockerSwarmGateway;
import com.lightningpom.platform.controlplane.observation.ControlPlaneMetrics;
import com.lightningpom.protocol.DockerContainerAction;
import com.lightningpom.protocol.DockerContainersResult;
import com.lightningpom.protocol.DockerImagesResult;
import com.lightningpom.protocol.DockerLogCloseReason;
import com.lightningpom.protocol.DockerNetworksResult;
import com.lightningpom.protocol.DockerVolumesResult;
import com.lightningpom.protocol.SwarmClusterActionArgs;
import com.lightningpom.protocol.SwarmLogTarget;
import com.lightningpom.protocol.SwarmNodesResult;
import com.lightningpom.protocol.SwarmServiceAction;
import com.lightningpom.protocol.SwarmServiceSpec;
import com.lightningpom.protocol.SwarmServicesResult;
import com.lightningpom.protocol.SwarmTasksResult;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * Docker and Swarm reads and writes, as the asset-operations service reaches the machine through the
 * gateway that holds its live session.
 *
 * <p>Every method is one synchronous request/answer pair; the two streamed reads (container logs and
 * Swarm logs) answer as server-sent events whose {@code closed}/{@code failed} event ends the stream.
 * The gateway owns the sockets, so the caller names the agent and never holds one.
 */
@RestController
@RequestMapping("/internal")
public class DockerGatewayInternalController {

    private static final long STREAM_TIMEOUT_MILLIS = 0L;

    private final DockerGateway docker;
    private final DockerSwarmGateway swarm;
    private final AgentStore agents;
    private final ControlPlaneMetrics metrics;

    public DockerGatewayInternalController(
            DockerGateway docker, DockerSwarmGateway swarm, AgentStore agents, ControlPlaneMetrics metrics) {
        this.docker = docker;
        this.swarm = swarm;
        this.agents = agents;
        this.metrics = metrics;
    }

    /** One page of containers. */
    @PostMapping("/docker-gateway/containers")
    public DockerListing<DockerContainersResult.Container> containers(@RequestBody InternalAgentRef ref) {
        return docker.containers(ref.resolve(agents));
    }

    /** One page of images. */
    @PostMapping("/docker-gateway/images")
    public DockerListing<DockerImagesResult.Image> images(@RequestBody InternalAgentRef ref) {
        return docker.images(ref.resolve(agents));
    }

    /** One page of networks. */
    @PostMapping("/docker-gateway/networks")
    public DockerListing<DockerNetworksResult.Network> networks(@RequestBody InternalAgentRef ref) {
        return docker.networks(ref.resolve(agents));
    }

    /** One page of volumes. */
    @PostMapping("/docker-gateway/volumes")
    public DockerListing<DockerVolumesResult.Volume> volumes(@RequestBody InternalAgentRef ref) {
        return docker.volumes(ref.resolve(agents));
    }

    /** Moves one container to a new state. */
    @PostMapping("/docker-gateway/act")
    public void act(@RequestBody ActRequest request) {
        AgentRecord agent = request.agent().resolve(agents);
        docker.act(agent, request.action(), request.containerId(), request.force());
    }

    /** Deletes one image. */
    @PostMapping("/docker-gateway/remove-image")
    public void removeImage(@RequestBody RemoveImageRequest request) {
        AgentRecord agent = request.agent().resolve(agents);
        docker.removeImage(agent, request.image(), request.force());
    }

    /** Pulls one image; progress frames arrive as SSE events and the stream ends with {@code done}/{@code failed}. */
    @PostMapping(value = "/docker-gateway/pull", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter pull(@RequestBody PullRequest request) {
        AgentRecord agent = request.agent().resolve(agents);
        SseEmitter emitter = new SseEmitter(STREAM_TIMEOUT_MILLIS);
        Thread.ofVirtual().start(() -> {
            try {
                docker.pull(
                        agent,
                        request.image(),
                        request.registryHost(),
                        request.credentials(),
                        progress -> InternalSse.send(metrics, emitter, "progress", progress));
                InternalSse.send(metrics, emitter, "done", new Done());
                emitter.complete();
            } catch (RuntimeException refused) {
                InternalSse.send(metrics, emitter, "failed", new Failure(refused.getMessage()));
                emitter.complete();
            }
        });
        return emitter;
    }

    /** Streams one container's logs; the reader disconnecting closes the upstream stream. */
    @PostMapping(value = "/docker-gateway/open-logs", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter openDockerLogs(@RequestBody OpenLogsRequest request) {
        AgentRecord agent = request.agent().resolve(agents);
        SseEmitter emitter = new SseEmitter(STREAM_TIMEOUT_MILLIS);
        AtomicReference<DockerLogStream> stream = new AtomicReference<>();
        AtomicBoolean done = new AtomicBoolean(false);
        Runnable finish = () -> {
            if (done.compareAndSet(false, true)) {
                closeQuietly(stream);
                emitter.complete();
            }
        };
        emitter.onCompletion(() -> closeQuietly(stream));
        emitter.onTimeout(() -> closeQuietly(stream));
        emitter.onError(disconnected -> closeQuietly(stream));
        adopt(
                stream,
                done,
                docker.openLogs(
                        agent, request.containerId(), request.tail(), request.follow(), new DockerLogListener() {
                            @Override
                            public void chunk(String text) {
                                InternalSse.send(metrics, emitter, "chunk", new Chunk(text));
                            }

                            @Override
                            public void closed(DockerLogCloseReason reason) {
                                InternalSse.send(metrics, emitter, "closed", new Closed(reason.name()));
                                finish.run();
                            }

                            @Override
                            public void failed(String reason) {
                                InternalSse.send(metrics, emitter, "failed", new Failure(reason));
                                finish.run();
                            }
                        }));
        return emitter;
    }

    /** One page of Swarm nodes. */
    @PostMapping("/swarm-gateway/nodes")
    public DockerListing<SwarmNodesResult.Node> swarmNodes(@RequestBody InternalAgentRef ref) {
        return swarm.nodes(ref.resolve(agents));
    }

    /** One page of Swarm services. */
    @PostMapping("/swarm-gateway/services")
    public DockerListing<SwarmServicesResult.Service> swarmServices(@RequestBody InternalAgentRef ref) {
        return swarm.services(ref.resolve(agents));
    }

    /** One page of Swarm tasks. */
    @PostMapping("/swarm-gateway/tasks")
    public DockerListing<SwarmTasksResult.Task> swarmTasks(@RequestBody InternalAgentRef ref) {
        return swarm.tasks(ref.resolve(agents));
    }

    /** Creates or rewrites one Swarm service; answers the engine's service id. */
    @PostMapping("/swarm-gateway/upsert-service")
    public UpsertServiceResponse upsertService(@RequestBody UpsertServiceRequest request) {
        AgentRecord agent = request.agent().resolve(agents);
        String id = swarm.upsertService(agent, request.spec(), request.serviceId(), request.version());
        return new UpsertServiceResponse(id);
    }

    /** Changes one existing Swarm service. */
    @PostMapping("/swarm-gateway/change-service")
    public void changeService(@RequestBody ChangeServiceRequest request) {
        AgentRecord agent = request.agent().resolve(agents);
        swarm.changeService(
                agent,
                request.action(),
                request.serviceId(),
                request.confirmName(),
                request.image(),
                request.version());
    }

    /** Runs one cluster-scoped Swarm action. */
    @PostMapping("/swarm-gateway/change-cluster")
    public void changeCluster(@RequestBody ChangeClusterRequest request) {
        AgentRecord agent = request.agent().resolve(agents);
        swarm.changeCluster(agent, request.action(), request.args());
    }

    /** Streams one Swarm service's or task's logs. */
    @PostMapping(value = "/swarm-gateway/open-logs", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter openSwarmLogs(@RequestBody OpenSwarmLogsRequest request) {
        AgentRecord agent = request.agent().resolve(agents);
        SseEmitter emitter = new SseEmitter(STREAM_TIMEOUT_MILLIS);
        AtomicReference<DockerLogStream> stream = new AtomicReference<>();
        AtomicBoolean done = new AtomicBoolean(false);
        Runnable finish = () -> {
            if (done.compareAndSet(false, true)) {
                closeQuietly(stream);
                emitter.complete();
            }
        };
        emitter.onCompletion(() -> closeQuietly(stream));
        emitter.onTimeout(() -> closeQuietly(stream));
        emitter.onError(disconnected -> closeQuietly(stream));
        adopt(
                stream,
                done,
                swarm.openLogs(
                        agent,
                        request.target(),
                        request.targetId(),
                        request.tail(),
                        request.follow(),
                        new DockerLogListener() {
                            @Override
                            public void chunk(String text) {
                                InternalSse.send(metrics, emitter, "chunk", new Chunk(text));
                            }

                            @Override
                            public void closed(DockerLogCloseReason reason) {
                                InternalSse.send(metrics, emitter, "closed", new Closed(reason.name()));
                                finish.run();
                            }

                            @Override
                            public void failed(String reason) {
                                InternalSse.send(metrics, emitter, "failed", new Failure(reason));
                                finish.run();
                            }
                        }));
        return emitter;
    }

    private static void adopt(AtomicReference<DockerLogStream> stream, AtomicBoolean done, DockerLogStream opened) {
        stream.set(opened);
        if (done.get()) {
            closeQuietly(stream);
        }
    }

    private static void closeQuietly(AtomicReference<DockerLogStream> stream) {
        try (DockerLogStream open = stream.getAndSet(null)) {
            // try-with-resources closes the opened stream once and skips a null reference.
        }
    }

    /** One container action: which container, which transition, and whether a running one may be forced. */
    public record ActRequest(InternalAgentRef agent, DockerContainerAction action, String containerId, boolean force) {}

    /** One image to delete. */
    public record RemoveImageRequest(InternalAgentRef agent, String image, boolean force) {}

    /** One image to pull; credentials are null for a public image. */
    public record PullRequest(
            InternalAgentRef agent, String image, String registryHost, DockerRegistryCredentials credentials) {}

    /** One container's log stream request. */
    public record OpenLogsRequest(InternalAgentRef agent, String containerId, int tail, boolean follow) {}

    /** One Swarm service upsert. */
    public record UpsertServiceRequest(InternalAgentRef agent, SwarmServiceSpec spec, String serviceId, long version) {}

    /** The id the engine assigned to the upserted service. */
    public record UpsertServiceResponse(String serviceId) {}

    /** One Swarm service change. */
    public record ChangeServiceRequest(
            InternalAgentRef agent,
            SwarmServiceAction action,
            String serviceId,
            String confirmName,
            String image,
            long version) {}

    /** One cluster action. */
    public record ChangeClusterRequest(
            InternalAgentRef agent, SwarmServiceAction action, SwarmClusterActionArgs args) {}

    /** One Swarm log stream request. */
    public record OpenSwarmLogsRequest(
            InternalAgentRef agent, SwarmLogTarget target, String targetId, int tail, boolean follow) {}

    /** One log chunk. */
    public record Chunk(String text) {}

    /** The stream closed with a reason. */
    public record Closed(String reason) {}

    /** The stream failed before closing. */
    public record Failure(String reason) {}

    /** The pull finished. */
    public record Done() {}
}
