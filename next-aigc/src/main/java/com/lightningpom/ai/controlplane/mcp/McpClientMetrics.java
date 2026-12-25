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
package com.lightningpom.ai.controlplane.mcp;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.stereotype.Component;

/**
 * The outbound MCP client's operational meters, published through the same registry as the pipeline's.
 *
 * <p>Tags are bounded vocabularies only: {@code server} is the tenant-scoped server id, and result words come
 * from fixed sets. URLs, header names, tool arguments and user ids never become tag values, so a noisy or
 * hostile remote cannot mint unbounded meter series.
 */
@Component
public final class McpClientMetrics {

    /** Every outbound interaction attempt, tagged by server and outcome word. */
    public static final String CLIENT_REQUESTS = "lightningpom.mcp.client.requests";

    /** Wall time per outbound interaction, tagged by server. */
    public static final String CLIENT_DURATION = "lightningpom.mcp.client.duration";

    /** Tool executions, tagged by server and the terminal status word. */
    public static final String TOOL_CALLS = "lightningpom.mcp.tool.calls";

    /** Leases currently held by runs; not a monotonic total. */
    public static final String CLIENT_ACTIVE = "lightningpom.mcp.client.active";

    /** Client holders kept warm in the tenant cache; not a monotonic total. */
    public static final String CLIENT_CACHED = "lightningpom.mcp.client.cached";

    private final MeterRegistry registry;
    private final ConcurrentHashMap<String, Counter> requests = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Counter> toolCalls = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Timer> durations = new ConcurrentHashMap<>();
    private final AtomicInteger active = new AtomicInteger();
    private final AtomicInteger cached = new AtomicInteger();

    public McpClientMetrics(MeterRegistry registry) {
        this.registry = registry;
        registry.gauge(CLIENT_ACTIVE, active);
        registry.gauge(CLIENT_CACHED, cached);
    }

    /** One remote interaction such as a connect, a tools discovery or a tool call. */
    public void clientRequest(UUID serverId, boolean ok, Duration elapsed) {
        String server = server(serverId);
        String result = ok ? "OK" : "ERROR";
        requests.computeIfAbsent(server + "|" + result, ignored -> requestCounter(server, result))
                .increment();
        durations
                .computeIfAbsent(
                        server,
                        key -> Timer.builder(CLIENT_DURATION)
                                .description("outbound MCP client interaction duration")
                                .tag("server", key)
                                .register(registry))
                .record(elapsed);
    }

    /** One model-driven tool execution with its terminal status. */
    public void toolCall(UUID serverId, String status) {
        String server = server(serverId);
        String result = status == null || status.isBlank() ? "ERROR" : status;
        toolCalls
                .computeIfAbsent(
                        server + "|" + result,
                        ignored -> Counter.builder(TOOL_CALLS)
                                .description("external MCP tool executions")
                                .tag("server", server)
                                .tag("result", result)
                                .register(registry))
                .increment();
    }

    /** Live lease count, refreshed after every acquire and release. */
    public void active(int value) {
        active.set(value);
    }

    /** Live holder count, refreshed after every cache change. */
    public void cached(int value) {
        cached.set(value);
    }

    private Counter requestCounter(String server, String result) {
        return Counter.builder(CLIENT_REQUESTS)
                .description("outbound MCP client interactions")
                .tag("server", server)
                .tag("result", result)
                .register(registry);
    }

    private static String server(UUID serverId) {
        return serverId == null ? "-" : serverId.toString();
    }
}
