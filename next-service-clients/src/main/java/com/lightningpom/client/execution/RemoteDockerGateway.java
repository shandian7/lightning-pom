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
package com.lightningpom.client.execution;

import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.docker.DockerRegistryCredentials;
import com.lightningpom.core.failure.Failures;
import com.lightningpom.core.port.DockerExec;
import com.lightningpom.core.port.DockerExecListener;
import com.lightningpom.core.port.DockerGateway;
import com.lightningpom.core.port.DockerListing;
import com.lightningpom.core.port.DockerLogListener;
import com.lightningpom.core.port.DockerLogStream;
import com.lightningpom.core.port.DockerSwarmGateway;
import com.lightningpom.core.port.InternalRequestSigner;
import com.lightningpom.protocol.DockerContainerAction;
import com.lightningpom.protocol.DockerContainersResult;
import com.lightningpom.protocol.DockerImagesResult;
import com.lightningpom.protocol.DockerNetworksResult;
import com.lightningpom.protocol.DockerPullProgress;
import com.lightningpom.protocol.DockerVolumesResult;
import com.lightningpom.protocol.SwarmClusterActionArgs;
import com.lightningpom.protocol.SwarmLogTarget;
import com.lightningpom.protocol.SwarmNodesResult;
import com.lightningpom.protocol.SwarmServiceAction;
import com.lightningpom.protocol.SwarmServiceSpec;
import com.lightningpom.protocol.SwarmServicesResult;
import com.lightningpom.protocol.SwarmTasksResult;
import java.net.http.WebSocket;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * Docker, Swarm and interactive exec, reached over the access gateway's internal doors.
 *
 * <p>The gateway owns the live agent session, so every call names the agent by tenant and id and the
 * gateway resolves the roster record on its side. Lists and writes are request/answer JSON; pulls and
 * log streams are server-sent events; an interactive exec is a duplex WebSocket bridged to the gateway's
 * own handle.
 */
public final class RemoteDockerGateway implements DockerGateway, DockerSwarmGateway {

    private final RestClient http;
    private final String baseUrl;
    private final RemoteDockerStreaming streaming;

    public RemoteDockerGateway(RestClient.Builder builder, String baseUrl) {
        this(builder, baseUrl, null);
    }

    public RemoteDockerGateway(RestClient.Builder builder, String baseUrl, InternalRequestSigner auth) {
        this.baseUrl = trimTrailingSlash(baseUrl);
        this.http = builder.baseUrl(this.baseUrl).build();
        this.streaming = new RemoteDockerStreaming(this.baseUrl, auth);
    }

    // ------------------------------- Docker -------------------------------

    @Override
    public DockerListing<DockerContainersResult.Container> containers(AgentRecord agent) {
        return post(
                "DockerGateway.containers",
                "/internal/docker-gateway/containers",
                ref(agent),
                new ParameterizedTypeReference<DockerListing<DockerContainersResult.Container>>() {});
    }

    @Override
    public DockerListing<DockerImagesResult.Image> images(AgentRecord agent) {
        return post(
                "DockerGateway.images",
                "/internal/docker-gateway/images",
                ref(agent),
                new ParameterizedTypeReference<DockerListing<DockerImagesResult.Image>>() {});
    }

    @Override
    public DockerListing<DockerNetworksResult.Network> networks(AgentRecord agent) {
        return post(
                "DockerGateway.networks",
                "/internal/docker-gateway/networks",
                ref(agent),
                new ParameterizedTypeReference<DockerListing<DockerNetworksResult.Network>>() {});
    }

    @Override
    public DockerListing<DockerVolumesResult.Volume> volumes(AgentRecord agent) {
        return post(
                "DockerGateway.volumes",
                "/internal/docker-gateway/volumes",
                ref(agent),
                new ParameterizedTypeReference<DockerListing<DockerVolumesResult.Volume>>() {});
    }

    @Override
    public void act(AgentRecord agent, DockerContainerAction action, String containerId, boolean force) {
        postVoid(
                "DockerGateway.act",
                "/internal/docker-gateway/act",
                new ActRequest(ref(agent), action, containerId, force));
    }

    @Override
    public void removeImage(AgentRecord agent, String image, boolean force) {
        postVoid(
                "DockerGateway.removeImage",
                "/internal/docker-gateway/remove-image",
                new RemoveImageRequest(ref(agent), image, force));
    }

    @Override
    public void pull(
            AgentRecord agent,
            String image,
            String registryHost,
            DockerRegistryCredentials credentials,
            Consumer<DockerPullProgress> progress) {
        streaming.pull(
                "DockerGateway.pull",
                "/internal/docker-gateway/pull",
                new PullRequest(ref(agent), image, registryHost, credentials),
                progress);
    }

    @Override
    public DockerLogStream openLogs(
            AgentRecord agent, String containerId, int tail, boolean follow, DockerLogListener listener) {
        return streaming.openLogStream(
                "DockerGateway.openLogs",
                "/internal/docker-gateway/open-logs",
                new OpenLogsRequest(ref(agent), containerId, tail, follow),
                listener);
    }

    @Override
    public DockerExec openExec(
            AgentRecord agent, String containerId, List<String> command, String user, DockerExecListener listener) {
        RemoteDockerExec exec = new RemoteDockerExec(listener);
        WebSocket socket = streaming.openWebSocket("/internal/docker-exec", exec);
        exec.attach(socket, new ClientFrame("open", ref(agent), containerId, command, user, null));
        return exec;
    }

    // ------------------------------- Swarm -------------------------------

    @Override
    public DockerListing<SwarmNodesResult.Node> nodes(AgentRecord agent) {
        return post(
                "DockerSwarmGateway.nodes",
                "/internal/swarm-gateway/nodes",
                ref(agent),
                new ParameterizedTypeReference<DockerListing<SwarmNodesResult.Node>>() {});
    }

    @Override
    public DockerListing<SwarmServicesResult.Service> services(AgentRecord agent) {
        return post(
                "DockerSwarmGateway.services",
                "/internal/swarm-gateway/services",
                ref(agent),
                new ParameterizedTypeReference<DockerListing<SwarmServicesResult.Service>>() {});
    }

    @Override
    public DockerListing<SwarmTasksResult.Task> tasks(AgentRecord agent) {
        return post(
                "DockerSwarmGateway.tasks",
                "/internal/swarm-gateway/tasks",
                ref(agent),
                new ParameterizedTypeReference<DockerListing<SwarmTasksResult.Task>>() {});
    }

    @Override
    public void changeService(
            AgentRecord agent,
            SwarmServiceAction action,
            String serviceId,
            String confirmName,
            String image,
            long version) {
        postVoid(
                "DockerSwarmGateway.changeService",
                "/internal/swarm-gateway/change-service",
                new ChangeServiceRequest(ref(agent), action, serviceId, confirmName, image, version));
    }

    @Override
    public String upsertService(AgentRecord agent, SwarmServiceSpec spec, String serviceId, long version) {
        UpsertServiceResponse answer = post(
                "DockerSwarmGateway.upsertService",
                "/internal/swarm-gateway/upsert-service",
                new UpsertServiceRequest(ref(agent), spec, serviceId, version),
                new ParameterizedTypeReference<UpsertServiceResponse>() {});
        return answer == null ? null : answer.serviceId();
    }

    @Override
    public void changeCluster(AgentRecord agent, SwarmServiceAction action, SwarmClusterActionArgs args) {
        postVoid(
                "DockerSwarmGateway.changeCluster",
                "/internal/swarm-gateway/change-cluster",
                new ChangeClusterRequest(ref(agent), action, args));
    }

    @Override
    public DockerLogStream openLogs(
            AgentRecord agent,
            SwarmLogTarget target,
            String targetId,
            int tail,
            boolean follow,
            DockerLogListener listener) {
        return streaming.openLogStream(
                "DockerSwarmGateway.openLogs",
                "/internal/swarm-gateway/open-logs",
                new OpenSwarmLogsRequest(ref(agent), target, targetId, tail, follow),
                listener);
    }

    // ------------------------------- plumbing -------------------------------

    private <T> T post(String operation, String path, Object body, ParameterizedTypeReference<T> answerType) {
        try {
            return http.post()
                    .uri(path)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(answerType);
        } catch (RestClientException failure) {
            return Failures.rethrow(ExecutionErrorDecoder.docker(operation, failure));
        }
    }

    private void postVoid(String operation, String path, Object body) {
        call(
                operation,
                () -> http.post()
                        .uri(path)
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(body)
                        .retrieve()
                        .toBodilessEntity());
    }

    private <T> T call(String operation, Supplier<T> call) {
        try {
            return call.get();
        } catch (RestClientException failure) {
            return Failures.rethrow(ExecutionErrorDecoder.docker(operation, failure));
        }
    }

    private static AgentRef ref(AgentRecord agent) {
        return new AgentRef(agent.tenant().toString(), agent.id().toString());
    }

    private static String trimTrailingSlash(String url) {
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }

    @Override
    public String toString() {
        return "RemoteDockerGateway[" + baseUrl + "]";
    }

    /** One agent named by tenant and id, the shape the gateway's internal doors resolve. */
    public record AgentRef(String tenantId, String agentId) {}

    public record ActRequest(AgentRef agent, DockerContainerAction action, String containerId, boolean force) {}

    public record RemoveImageRequest(AgentRef agent, String image, boolean force) {}

    public record PullRequest(
            AgentRef agent, String image, String registryHost, DockerRegistryCredentials credentials) {}

    public record OpenLogsRequest(AgentRef agent, String containerId, int tail, boolean follow) {}

    public record UpsertServiceRequest(AgentRef agent, SwarmServiceSpec spec, String serviceId, long version) {}

    public record UpsertServiceResponse(String serviceId) {}

    public record ChangeServiceRequest(
            AgentRef agent,
            SwarmServiceAction action,
            String serviceId,
            String confirmName,
            String image,
            long version) {}

    public record ChangeClusterRequest(AgentRef agent, SwarmServiceAction action, SwarmClusterActionArgs args) {}

    public record OpenSwarmLogsRequest(
            AgentRef agent, SwarmLogTarget target, String targetId, int tail, boolean follow) {}

    public record Chunk(String text) {}

    public record Closed(String reason) {}

    public record Failure(String reason) {}

    public record ClientFrame(
            String type, AgentRef agent, String containerId, List<String> command, String user, String text) {}

    public record ExecFrame(String type, String stream, String text, Integer exitCode, String reason) {}
}
