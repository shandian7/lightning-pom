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
import com.lightningpom.core.port.AgentUnreachableException;
import com.lightningpom.core.port.DockerExec;
import com.lightningpom.core.port.DockerExecListener;
import com.lightningpom.core.port.DockerGateway;
import com.lightningpom.core.port.DockerListing;
import com.lightningpom.core.port.DockerLogListener;
import com.lightningpom.core.port.DockerLogStream;
import com.lightningpom.core.port.DockerRejectedException;
import com.lightningpom.core.port.DockerSwarmGateway;
import com.lightningpom.protocol.DockerContainerAction;
import com.lightningpom.protocol.DockerContainersResult;
import com.lightningpom.protocol.DockerExecStream;
import com.lightningpom.protocol.DockerImagesResult;
import com.lightningpom.protocol.DockerLogCloseReason;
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
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Docker, Swarm and interactive exec, reached over the access gateway's internal doors.
 *
 * <p>The gateway owns the live agent session, so every call names the agent by tenant and id and the
 * gateway resolves the roster record on its side. Lists and writes are request/answer JSON; pulls and
 * log streams are server-sent events; an interactive exec is a duplex WebSocket bridged to the gateway's
 * own handle.
 */
public final class RemoteDockerGateway implements DockerGateway, DockerSwarmGateway {

    private static final String SERVICE = "access-gateway";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final RestClient http;
    private final String baseUrl;
    private final HttpClient streams;

    public RemoteDockerGateway(RestClient.Builder builder, String baseUrl) {
        this.baseUrl = trimTrailingSlash(baseUrl);
        this.http = builder.baseUrl(this.baseUrl).build();
        this.streams = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(10))
                .build();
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
        String operation = "DockerGateway.pull";
        HttpResponse<InputStream> response = sendStreaming(
                operation,
                eventStreamRequest(
                        "/internal/docker-gateway/pull",
                        new PullRequest(ref(agent), image, registryHost, credentials)));
        if (response.statusCode() != 200) {
            throw ExecutionErrorDecoder.dockerStatus(operation, response.statusCode(), readAll(response.body()));
        }
        boolean[] finished = {false};
        try (BufferedReader reader = reader(response.body())) {
            parseEvents(reader, (event, data) -> {
                switch (event == null ? "" : event) {
                    case "progress" -> progress.accept(JSON.readValue(data, DockerPullProgress.class));
                    case "done" -> finished[0] = true;
                    case "failed" ->
                        throw new DockerRejectedException(
                                DockerRejectedException.Reason.FAILED,
                                JSON.readValue(data, Failure.class).reason());
                    default -> {
                        // An unknown event is a newer gateway's addition; ignoring it keeps the pull usable.
                    }
                }
            });
        } catch (IOException closed) {
            throw new IllegalStateException(SERVICE + " closed the pull stream for " + operation, closed);
        }
        if (!finished[0]) {
            throw new DockerRejectedException(
                    DockerRejectedException.Reason.FAILED, "the pull stream ended before it finished");
        }
    }

    @Override
    public DockerLogStream openLogs(
            AgentRecord agent, String containerId, int tail, boolean follow, DockerLogListener listener) {
        return openLogStream(
                "DockerGateway.openLogs",
                "/internal/docker-gateway/open-logs",
                new OpenLogsRequest(ref(agent), containerId, tail, follow),
                listener);
    }

    @Override
    public DockerExec openExec(
            AgentRecord agent, String containerId, List<String> command, String user, DockerExecListener listener) {
        URI uri = URI.create(webSocketBase() + "/internal/docker-exec");
        RemoteExec exec = new RemoteExec(listener);
        try {
            WebSocket socket = streams.newWebSocketBuilder()
                    .connectTimeout(Duration.ofSeconds(10))
                    .buildAsync(uri, exec)
                    .get(15, TimeUnit.SECONDS);
            exec.attach(socket, new ClientFrame("open", ref(agent), containerId, command, user, null));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AgentUnreachableException(SERVICE + " was interrupted opening docker exec", interrupted);
        } catch (ExecutionException | TimeoutException failure) {
            throw new IllegalStateException(SERVICE + " could not open the docker exec bridge", failure);
        }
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
        return openLogStream(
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
            throw ExecutionErrorDecoder.docker(operation, failure);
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
            throw ExecutionErrorDecoder.docker(operation, failure);
        }
    }

    private HttpRequest eventStreamRequest(String path, Object body) {
        return HttpRequest.newBuilder(URI.create(baseUrl + path))
                .header("Content-Type", MediaType.APPLICATION_JSON_VALUE)
                .header("Accept", MediaType.TEXT_EVENT_STREAM_VALUE)
                .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body)))
                .build();
    }

    private HttpResponse<InputStream> sendStreaming(String operation, HttpRequest request) {
        try {
            return streams.send(request, HttpResponse.BodyHandlers.ofInputStream());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(SERVICE + " was interrupted for " + operation, interrupted);
        } catch (IOException failure) {
            throw new IllegalStateException(SERVICE + " could not be reached for " + operation, failure);
        }
    }

    private DockerLogStream openLogStream(String operation, String path, Object body, DockerLogListener listener) {
        HttpResponse<InputStream> response = sendStreaming(operation, eventStreamRequest(path, body));
        if (response.statusCode() != 200) {
            throw ExecutionErrorDecoder.dockerStatus(operation, response.statusCode(), readAll(response.body()));
        }
        InputStream input = response.body();
        AtomicBoolean finished = new AtomicBoolean(false);
        AtomicBoolean closed = new AtomicBoolean(false);
        Thread.ofVirtual().name("docker-log-", 0).start(() -> {
            try (BufferedReader reader = reader(input)) {
                parseEvents(reader, (event, data) -> {
                    switch (event == null ? "" : event) {
                        case "chunk" -> {
                            if (!closed.get()) {
                                listener.chunk(JSON.readValue(data, Chunk.class).text());
                            }
                        }
                        case "closed" -> {
                            if (finished.compareAndSet(false, true) && !closed.get()) {
                                listener.closed(DockerLogCloseReason.valueOf(
                                        JSON.readValue(data, Closed.class).reason()));
                            }
                        }
                        case "failed" -> {
                            if (finished.compareAndSet(false, true) && !closed.get()) {
                                listener.failed(
                                        JSON.readValue(data, Failure.class).reason());
                            }
                        }
                        default -> {
                            // Unknown events are ignored so a newer gateway stays compatible.
                        }
                    }
                });
            } catch (IOException | RuntimeException lost) {
                if (finished.compareAndSet(false, true) && !closed.get()) {
                    listener.failed("STREAM_CLOSED");
                }
            }
        });
        return new DockerLogStream() {
            @Override
            public void close() {
                if (!finished.compareAndSet(false, true)) {
                    return;
                }
                closed.set(true);
                try {
                    input.close();
                } catch (IOException ignored) {
                    // The stream may already have ended on its own.
                }
            }
        };
    }

    private static BufferedReader reader(InputStream input) {
        return new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8));
    }

    private static void parseEvents(BufferedReader reader, EventSink sink) throws IOException {
        String event = null;
        StringBuilder data = new StringBuilder();
        String line;
        while ((line = reader.readLine()) != null) {
            if (line.isEmpty()) {
                if (data.length() > 0) {
                    sink.on(event, data.toString());
                    event = null;
                    data.setLength(0);
                }
            } else if (line.startsWith("event:")) {
                event = line.substring("event:".length()).trim();
            } else if (line.startsWith("data:")) {
                if (data.length() > 0) {
                    data.append('\n');
                }
                data.append(line.substring("data:".length()).stripLeading());
            }
        }
        if (data.length() > 0) {
            sink.on(event, data.toString());
        }
    }

    private static String readAll(InputStream input) {
        try (InputStream body = input) {
            return new String(body.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException unreadable) {
            return "";
        }
    }

    private String webSocketBase() {
        if (baseUrl.startsWith("https://")) {
            return "wss://" + baseUrl.substring("https://".length());
        }
        if (baseUrl.startsWith("http://")) {
            return "ws://" + baseUrl.substring("http://".length());
        }
        return baseUrl;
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

    @FunctionalInterface
    private interface EventSink {
        void on(String event, String data);
    }

    /** The duplex WebSocket bridge for one interactive exec session. */
    private static final class RemoteExec extends DockerExec implements WebSocket.Listener {

        private final DockerExecListener listener;
        private final AtomicReference<WebSocket> socket = new AtomicReference<>();
        private final AtomicBoolean finished = new AtomicBoolean(false);
        private final AtomicBoolean closed = new AtomicBoolean(false);
        private final StringBuilder partial = new StringBuilder();

        private RemoteExec(DockerExecListener listener) {
            this.listener = listener;
        }

        private void attach(WebSocket transport, ClientFrame open) {
            socket.set(transport);
            if (closed.get()) {
                transport.abort();
                return;
            }
            transport.sendText(JSON.writeValueAsString(open), true).whenComplete((ignored, failure) -> {
                if (failure != null && finished.compareAndSet(false, true)) {
                    listener.failed("OPEN_FAILED");
                }
            });
        }

        @Override
        public void input(String text) {
            send(new ClientFrame("input", null, null, null, null, text));
        }

        @Override
        public void closeInput() {
            send(new ClientFrame("closeInput", null, null, null, null, null));
        }

        @Override
        public void close() {
            if (!closed.compareAndSet(false, true)) {
                return;
            }
            WebSocket transport = socket.get();
            if (transport == null) {
                return;
            }
            if (finished.get()) {
                transport.abort();
                return;
            }
            transport
                    .sendText(JSON.writeValueAsString(new ClientFrame("cancel", null, null, null, null, null)), true)
                    .orTimeout(1, TimeUnit.SECONDS)
                    .whenComplete((ignored, failure) -> transport.abort());
        }

        private void send(ClientFrame frame) {
            WebSocket transport = socket.get();
            if (transport != null && !closed.get() && !finished.get()) {
                transport.sendText(JSON.writeValueAsString(frame), true);
            }
        }

        @Override
        public void onOpen(WebSocket webSocket) {
            webSocket.request(1);
        }

        @Override
        public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
            partial.append(data);
            if (last) {
                String text = partial.toString();
                partial.setLength(0);
                receive(text);
            }
            webSocket.request(1);
            return null;
        }

        private void receive(String text) {
            ExecFrame frame = JSON.readValue(text, ExecFrame.class);
            switch (frame.type() == null ? "" : frame.type()) {
                case "opened" -> {
                    // The gateway accepted the open frame; output follows.
                }
                case "output" -> {
                    if (!finished.get()) {
                        listener.output(DockerExecStream.valueOf(frame.stream()), frame.text());
                    }
                }
                case "exit" -> {
                    if (finished.compareAndSet(false, true) && !closed.get() && frame.exitCode() != null) {
                        listener.exit(frame.exitCode());
                    }
                }
                case "failed" -> {
                    if (finished.compareAndSet(false, true) && !closed.get()) {
                        listener.failed(frame.reason());
                    }
                }
                default -> {
                    // Unknown frames are ignored so a newer gateway stays compatible.
                }
            }
        }

        @Override
        public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
            if (finished.compareAndSet(false, true) && !closed.get()) {
                listener.failed("SESSION_CLOSED");
            }
            return null;
        }

        @Override
        public void onError(WebSocket webSocket, Throwable error) {
            if (finished.compareAndSet(false, true) && !closed.get()) {
                listener.failed("TRANSPORT_ERROR");
            }
        }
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
