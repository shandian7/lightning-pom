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
package com.lightningpom.ai.controlplane.mcp.client;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import tools.jackson.databind.JsonNode;

/** Loopback-only MCP fixture; no external network is used. */
public final class McpTestServer implements AutoCloseable {

    @FunctionalInterface
    public interface Handler {
        void handle(HttpExchange exchange, JsonNode request) throws IOException;
    }

    public record Reply(int status, String contentType, byte[] body, Map<String, String> headers) {
        static Reply json(int status, String body) {
            return new Reply(status, "application/json", body.getBytes(StandardCharsets.UTF_8), Map.of());
        }

        static Reply json(JsonNode request, Object result) {
            String body = McpClientJson.write(
                    Map.of("jsonrpc", "2.0", "id", request.get("id").asLong(), "result", result));
            return json(200, body);
        }

        static Reply accepted() {
            return new Reply(202, null, new byte[0], Map.of());
        }

        static Reply sse(String body) {
            return new Reply(200, "text/event-stream", body.getBytes(StandardCharsets.UTF_8), Map.of());
        }
    }

    public record Received(JsonNode body, String sessionId, String protocol, String authorization) {
        String method() {
            return body.path("method").asString();
        }
    }

    private final HttpServer server;
    private final ExecutorService executor = Executors.newCachedThreadPool();
    final CopyOnWriteArrayList<Received> requests = new CopyOnWriteArrayList<>();
    public volatile Handler fallback;

    public McpTestServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(executor);
        server.createContext("/mcp", exchange -> {
            JsonNode request = null;
            try {
                byte[] raw = exchange.getRequestBody().readAllBytes();
                request = raw.length == 0 ? McpClientJson.JSON.createObjectNode() : McpClientJson.read(raw);
                requests.add(new Received(
                        request,
                        exchange.getRequestHeaders().getFirst("Mcp-Session-Id"),
                        exchange.getRequestHeaders().getFirst("MCP-Protocol-Version"),
                        exchange.getRequestHeaders().getFirst("Authorization")));
                String method = request.path("method").asString();
                if ("initialize".equals(method)) {
                    Reply reply = Reply.json(
                            request,
                            Map.of(
                                    "protocolVersion", "2025-11-25",
                                    "capabilities", Map.of(),
                                    "serverInfo", Map.of("name", "fixture", "version", "1")));
                    reply = new Reply(
                            reply.status(), reply.contentType(), reply.body(), Map.of("Mcp-Session-Id", "session-1"));
                    send(exchange, reply);
                } else if ("notifications/initialized".equals(method) || "notifications/cancelled".equals(method)) {
                    send(exchange, Reply.accepted());
                } else if (fallback != null) {
                    fallback.handle(exchange, request);
                } else {
                    send(exchange, new Reply(404, "text/plain", new byte[0], Map.of()));
                }
            } catch (RuntimeException failure) {
                exchange.close();
            }
        });
        server.start();
    }

    public String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/mcp";
    }

    public void send(HttpExchange exchange, Reply reply) throws IOException {
        if (reply.contentType() != null) {
            exchange.getResponseHeaders().set("Content-Type", reply.contentType());
        }
        reply.headers().forEach((name, value) -> exchange.getResponseHeaders().set(name, value));
        exchange.sendResponseHeaders(reply.status(), reply.body().length == 0 ? -1 : reply.body().length);
        if (reply.body().length > 0) {
            exchange.getResponseBody().write(reply.body());
        }
        exchange.close();
    }

    public List<Received> requests(String method) {
        return requests.stream().filter(r -> r.method().equals(method)).toList();
    }

    @Override
    public void close() {
        server.stop(0);
        executor.shutdownNow();
    }
}
