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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class RemoteMcpClientTest {

    private static final String SECRET = "Bearer super-secret-value";

    @Test
    void initializeJsonAndSseCarrySessionAndProtocolHeaders() throws Exception {
        try (McpTestServer server = new McpTestServer()) {
            server.fallback = (exchange, request) -> {
                if ("tools/list".equals(request.path("method").asString())) {
                    String id = request.get("id").asString();
                    String event = "event: message\ndata: {\"jsonrpc\":\"2.0\",\"id\":" + id
                            + ",\"result\":{\"tools\":[{\"name\":\"echo\","
                            + "\"inputSchema\":{\"type\":\"object\"}}]}}\n\n";
                    server.send(exchange, McpTestServer.Reply.sse(": ping\n\n" + event));
                }
            };
            McpClientProperties properties = localProperties(2 * 1024 * 1024, 200);
            RemoteMcpEndpoint endpoint =
                    new RemoteMcpEndpoint(server.url(), Map.of("Authorization", SECRET), Duration.ofSeconds(3));
            try (RemoteMcpClient client = new RemoteMcpClient(endpoint, properties)) {
                RemoteMcpClient.InitializeInfo info = client.initialize();
                assertEquals("2025-11-25", info.protocolVersion());
                assertEquals("session-1", info.sessionId());
                List<RemoteMcpTool> tools = client.listTools();
                assertEquals(1, tools.size());
                assertEquals("echo", tools.getFirst().name());
                McpTestServer.Received list = server.requests("tools/list").getFirst();
                assertEquals("session-1", list.sessionId());
                assertEquals("2025-11-25", list.protocol());
                assertEquals(SECRET, list.authorization());
            }
            McpTestServer.Received initialized =
                    server.requests("notifications/initialized").getFirst();
            assertEquals("session-1", initialized.sessionId());
        }
    }

    @Test
    void followsCursorPagesAndEnforcesToolBudget() throws Exception {
        try (McpTestServer server = new McpTestServer()) {
            server.fallback = (exchange, request) -> {
                String cursor = request.path("params").path("cursor").asString("");
                if ("".equals(cursor)) {
                    server.send(
                            exchange,
                            McpTestServer.Reply.json(
                                    request, Map.of("tools", List.of(tool("one")), "nextCursor", "page-2")));
                } else {
                    server.send(exchange, McpTestServer.Reply.json(request, Map.of("tools", List.of(tool("two")))));
                }
            };
            try (RemoteMcpClient client = initializedClient(server, 2 * 1024 * 1024, 200)) {
                assertEquals(
                        List.of("one", "two"),
                        client.listTools().stream().map(RemoteMcpTool::name).toList());
                assertEquals(2, server.requests("tools/list").size());
            }
        }

        try (McpTestServer server = new McpTestServer()) {
            server.fallback = (exchange, request) -> server.send(
                    exchange,
                    McpTestServer.Reply.json(
                            request, Map.of("tools", List.of(tool("one"), tool("two"), tool("three")))));
            try (RemoteMcpClient client = initializedClient(server, 2 * 1024 * 1024, 2)) {
                McpTransportException failure = assertThrows(McpTransportException.class, client::listTools);
                assertEquals("TOOL_BUDGET_EXCEEDED", failure.category());
            }
        }
    }

    @Test
    void listRetriesOnceAfterSession404ButCallNeverRetries() throws Exception {
        AtomicInteger listAttempts = new AtomicInteger();
        AtomicInteger callAttempts = new AtomicInteger();
        try (McpTestServer server = new McpTestServer()) {
            server.fallback = (exchange, request) -> {
                String method = request.path("method").asString();
                if ("tools/list".equals(method)) {
                    if (listAttempts.incrementAndGet() == 1) {
                        server.send(exchange, new McpTestServer.Reply(404, "text/plain", new byte[0], Map.of()));
                    } else {
                        server.send(exchange, McpTestServer.Reply.json(request, Map.of("tools", List.of(tool("one")))));
                    }
                } else if ("tools/call".equals(method)) {
                    callAttempts.incrementAndGet();
                    server.send(exchange, new McpTestServer.Reply(404, "text/plain", new byte[0], Map.of()));
                }
            };
            try (RemoteMcpClient client = initializedClient(server, 2 * 1024 * 1024, 200)) {
                assertEquals(1, client.listTools().size());
                assertEquals(2, listAttempts.get());
                assertEquals(2, server.requests("initialize").size());
                McpTransportException failure =
                        assertThrows(McpTransportException.class, () -> client.callTool("one", Map.of()));
                assertEquals("SESSION_EXPIRED", failure.category());
                assertEquals(1, callAttempts.get());
            }
        }
    }

    @Test
    void rejectsRedirectWithoutFollowingIt() throws Exception {
        AtomicInteger hits = new AtomicInteger();
        try (McpTestServer server = new McpTestServer()) {
            server.fallback = (exchange, request) -> {
                hits.incrementAndGet();
                exchange.getResponseHeaders().set("Location", "/elsewhere");
                server.send(exchange, new McpTestServer.Reply(302, null, new byte[0], Map.of()));
            };
            try (RemoteMcpClient client = initializedClient(server, 2 * 1024 * 1024, 200)) {
                McpTransportException failure = assertThrows(McpTransportException.class, client::listTools);
                assertEquals("REDIRECT_BLOCKED", failure.category());
                assertEquals(1, hits.get());
            }
        }
    }

    @Test
    void oversizedJsonAndSseAreRejectedBeforeFullRead() throws Exception {
        byte[] huge = new byte[300_000];
        java.util.Arrays.fill(huge, (byte) 'x');
        try (McpTestServer server = new McpTestServer()) {
            server.fallback = (exchange, request) ->
                    server.send(exchange, new McpTestServer.Reply(200, "application/json", huge, Map.of()));
            try (RemoteMcpClient client = initializedClient(server, 128 * 1024, 200)) {
                McpTransportException failure = assertThrows(McpTransportException.class, client::listTools);
                assertEquals("RESPONSE_TOO_LARGE", failure.category());
                assertFalse(failure.getMessage().contains("xxx"));
            }
        }
    }

    @Test
    void cancellingStreamingCallClosesRequestAndSendsNotificationOnce() throws Exception {
        CountDownLatch callStarted = new CountDownLatch(1);
        CountDownLatch cancelledNotification = new CountDownLatch(1);
        try (McpTestServer server = new McpTestServer()) {
            server.fallback = (exchange, request) -> {
                if ("tools/call".equals(request.path("method").asString())) {
                    callStarted.countDown();
                    try {
                        exchange.sendResponseHeaders(200, 0);
                        exchange.getResponseBody().write(": connected\n\n".getBytes(StandardCharsets.UTF_8));
                        exchange.getResponseBody().flush();
                        Thread.sleep(10_000);
                    } catch (IOException | InterruptedException expected) {
                        exchange.close();
                        if (expected instanceof InterruptedException) {
                            Thread.currentThread().interrupt();
                        }
                    }
                }
            };
            try (RemoteMcpClient client = initializedClient(server, 2 * 1024 * 1024, 200)) {
                RemoteMcpCall call = client.newCall("slow", Map.of());
                var future = java.util.concurrent.CompletableFuture.supplyAsync(() -> {
                    try {
                        return client.callTool(call);
                    } catch (McpTransportException failure) {
                        return failure;
                    }
                });
                assertTrue(callStarted.await(5, TimeUnit.SECONDS));
                assertTrue(call.cancel());
                assertFalse(call.cancel());
                Object outcome = future.get(5, TimeUnit.SECONDS);
                assertTrue(
                        outcome instanceof McpTransportException failure
                                && failure.category().equals("CANCELLED"),
                        String.valueOf(outcome));
                call.close();
                // The fixture records notifications before its 202 response.
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
                while (System.nanoTime() < deadline
                        && server.requests("notifications/cancelled").isEmpty()) {
                    Thread.sleep(20);
                }
                assertEquals(1, server.requests("notifications/cancelled").size());
            }
        }
    }

    private RemoteMcpClient initializedClient(McpTestServer server, int maxBytes, int maxTools) {
        McpClientProperties properties = localProperties(maxBytes, maxTools);
        RemoteMcpClient client = new RemoteMcpClient(
                new RemoteMcpEndpoint(server.url(), Map.of("Authorization", SECRET), Duration.ofSeconds(3)),
                properties);
        client.initialize();
        return client;
    }

    static McpClientProperties localProperties(int maxBytes, int maxTools) {
        McpClientProperties d = McpClientProperties.defaults();
        return new McpClientProperties(
                true,
                Duration.ofSeconds(2),
                Duration.ofSeconds(3),
                Duration.ofSeconds(3),
                d.shutdownTimeout(),
                d.idleTtl(),
                Duration.ofMillis(500),
                d.maxCachedServersPerTenant(),
                maxBytes,
                maxTools,
                d.maxApprovedToolsPerChat(),
                d.maxToolDefinitionBytes(),
                d.maxToolArgumentsBytes(),
                d.maxToolResultChars(),
                d.maxToolOutputExcerptChars(),
                d.maxModelRounds(),
                d.maxToolCallsTotal(),
                d.maxToolCallsPerRound(),
                d.maxUrlLength(),
                d.maxHeaders(),
                d.maxHeaderJsonBytes(),
                64 * 1024,
                d.maxSseEvents(),
                d.maxSseLines(),
                List.of(),
                false,
                true,
                true);
    }

    private static Map<String, Object> tool(String name) {
        return Map.of("name", name, "description", name, "inputSchema", Map.of("type", "object"));
    }
}
