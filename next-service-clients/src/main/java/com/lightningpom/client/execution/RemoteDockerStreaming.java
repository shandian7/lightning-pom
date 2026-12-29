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

import com.lightningpom.core.failure.Failures;
import com.lightningpom.core.port.AgentUnreachableException;
import com.lightningpom.core.port.DockerLogListener;
import com.lightningpom.core.port.DockerLogStream;
import com.lightningpom.core.port.DockerRejectedException;
import com.lightningpom.core.port.InternalRequestSigner;
import com.lightningpom.protocol.DockerLogCloseReason;
import com.lightningpom.protocol.DockerPullProgress;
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
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import org.springframework.http.MediaType;
import tools.jackson.databind.json.JsonMapper;

/** Pull progress, log streams and WebSocket transport for {@link RemoteDockerGateway}. */
final class RemoteDockerStreaming {

    private static final String SERVICE = "access-gateway";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final String baseUrl;
    private final HttpClient streams;
    private final InternalRequestSigner auth;

    RemoteDockerStreaming(String baseUrl) {
        this(baseUrl, null);
    }

    RemoteDockerStreaming(String baseUrl, InternalRequestSigner auth) {
        this.baseUrl = baseUrl;
        this.auth = auth;
        this.streams = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(10))
                .build();
    }

    void pull(String operation, String path, Object body, Consumer<DockerPullProgress> progress) {
        HttpResponse<InputStream> response = sendStreaming(operation, eventStreamRequest(path, body));
        if (response.statusCode() != 200) {
            Failures.rethrow(
                    ExecutionErrorDecoder.dockerStatus(operation, response.statusCode(), readAll(response.body())));
            return;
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
                                JSON.readValue(data, RemoteDockerGateway.Failure.class)
                                        .reason());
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

    WebSocket openWebSocket(String path, WebSocket.Listener listener) {
        URI uri = URI.create(webSocketBase() + path);
        try {
            WebSocket.Builder builder = streams.newWebSocketBuilder().connectTimeout(Duration.ofSeconds(10));
            authorize(builder, "GET", path, uri);
            return builder.buildAsync(uri, listener).get(15, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AgentUnreachableException(SERVICE + " was interrupted opening docker exec", interrupted);
        } catch (ExecutionException | TimeoutException failure) {
            throw new IllegalStateException(SERVICE + " could not open the docker exec bridge", failure);
        }
    }

    DockerLogStream openLogStream(String operation, String path, Object body, DockerLogListener listener) {
        HttpResponse<InputStream> response = sendStreaming(operation, eventStreamRequest(path, body));
        if (response.statusCode() != 200) {
            return Failures.rethrow(
                    ExecutionErrorDecoder.dockerStatus(operation, response.statusCode(), readAll(response.body())));
        }
        InputStream input = response.body();
        AtomicBoolean finished = new AtomicBoolean(false);
        AtomicBoolean closed = new AtomicBoolean(false);
        Thread.ofVirtual().name("docker-log-", 0).start(() -> {
            try (BufferedReader reader = reader(input)) {
                parseEvents(reader, (event, data) -> dispatchLogEvent(event, data, listener, finished, closed));
            } catch (IOException | RuntimeException lost) {
                if (finished.compareAndSet(false, true) && !closed.get()) {
                    listener.failed("STREAM_CLOSED");
                }
            }
        });
        return closingLogStream(input, finished, closed);
    }

    private static void dispatchLogEvent(
            String event, String data, DockerLogListener listener, AtomicBoolean finished, AtomicBoolean closed) {
        switch (event == null ? "" : event) {
            case "chunk" -> {
                if (!closed.get()) {
                    listener.chunk(JSON.readValue(data, RemoteDockerGateway.Chunk.class)
                            .text());
                }
            }
            case "closed" -> {
                if (finished.compareAndSet(false, true) && !closed.get()) {
                    listener.closed(DockerLogCloseReason.valueOf(JSON.readValue(data, RemoteDockerGateway.Closed.class)
                            .reason()));
                }
            }
            case "failed" -> {
                if (finished.compareAndSet(false, true) && !closed.get()) {
                    listener.failed(JSON.readValue(data, RemoteDockerGateway.Failure.class)
                            .reason());
                }
            }
            default -> {
                // Unknown events are ignored so a newer gateway stays compatible.
            }
        }
    }

    private static DockerLogStream closingLogStream(InputStream input, AtomicBoolean finished, AtomicBoolean closed) {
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

    private HttpRequest eventStreamRequest(String path, Object body) {
        URI uri = URI.create(baseUrl + path);
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri)
                .header("Content-Type", MediaType.APPLICATION_JSON_VALUE)
                .header("Accept", MediaType.TEXT_EVENT_STREAM_VALUE);
        String token = auth == null ? null : auth.headerValue("POST", path, uri);
        if (token != null) {
            builder.header(InternalRequestSigner.HEADER, token);
        }
        return builder.POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body)))
                .build();
    }

    private void authorize(WebSocket.Builder builder, String method, String path, URI uri) {
        String token = auth == null ? null : auth.headerValue(method, path, uri);
        if (token != null) {
            builder.header(InternalRequestSigner.HEADER, token);
        }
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

    @FunctionalInterface
    private interface EventSink {
        void on(String event, String data);
    }
}
