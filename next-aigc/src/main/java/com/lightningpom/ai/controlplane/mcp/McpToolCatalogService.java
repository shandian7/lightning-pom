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

import com.lightningpom.ai.controlplane.mcp.client.RemoteMcpClient;
import com.lightningpom.ai.controlplane.mcp.client.RemoteMcpTool;
import com.lightningpom.ai.core.mcp.McpServerStore;
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.mcp.McpServer;
import com.lightningpom.core.security.Principal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;

/** Remote discovery and durable review snapshots. */
@Service
public final class McpToolCatalogService {

    public static final String TEST_ACTION = "mcp.server.test";

    private final McpServerService servers;
    private final McpServerStore store;
    private final McpClientProvider provider;
    private final McpClientMetrics metrics;
    private final AuditRecorder audit;
    private final Clock clock;

    public McpToolCatalogService(
            McpServerService servers,
            McpServerStore store,
            McpClientProvider provider,
            McpClientMetrics metrics,
            AuditRecorder audit,
            Clock clock) {
        this.servers = servers;
        this.store = store;
        this.provider = provider;
        this.metrics = metrics;
        this.audit = audit;
        this.clock = clock;
    }

    public ConnectionTest test(Principal caller, java.util.UUID serverId) {
        servers.requireManage(caller);
        McpServer server = servers.find(caller, serverId);
        long started = System.nanoTime();
        try (McpClientProvider.Lease lease = provider.acquire(caller, server)) {
            RemoteMcpClient.InitializeInfo info = lease.client().initialize();
            List<RemoteMcpTool> tools = lease.client().listTools();
            metrics.clientRequest(server.id(), true, elapsed(started));
            auditTest(caller, server, "OK", tools.size());
            return new ConnectionTest(true, "OK", info.protocolVersion(), null, null, tools.size(), null);
        } catch (com.lightningpom.ai.controlplane.mcp.client.McpTransportException | IllegalArgumentException failure) {
            metrics.clientRequest(server.id(), false, elapsed(started));
            String category = failure instanceof com.lightningpom.ai.controlplane.mcp.client.McpTransportException e
                    ? e.category()
                    : "UNREACHABLE";
            auditTest(caller, server, category, null);
            return new ConnectionTest(false, category, null, null, null, null, "the MCP server connection failed");
        }
    }

    public McpServerStore.SyncCounts sync(Principal caller, java.util.UUID serverId) {
        servers.requireManage(caller);
        McpServer server = servers.find(caller, serverId);
        List<RemoteMcpTool> remote;
        long started = System.nanoTime();
        boolean ok = false;
        try (McpClientProvider.Lease lease = provider.acquire(caller, server)) {
            remote = lease.client().listTools();
            ok = true;
        } finally {
            metrics.clientRequest(server.id(), ok, elapsed(started));
        }
        List<McpServerStore.DiscoveredTool> discovered = new ArrayList<>();
        for (RemoteMcpTool tool : remote) {
            String definition = McpJson.write(tool.definition());
            String schema = McpJson.write(tool.inputSchema());
            String annotations = McpJson.write(tool.annotations());
            discovered.add(new McpServerStore.DiscoveredTool(
                    tool.name(),
                    tool.description(),
                    schema,
                    definition,
                    sha256Canonical(tool.definition()),
                    annotations));
        }
        McpServerStore.SyncCounts counts =
                store.replaceDiscoveredTools(caller.tenant(), serverId, discovered, clock.instant());
        audit.append(AuditEvent.of(
                caller.tenant(),
                caller.id(),
                TEST_ACTION,
                AuditTargets.MCP_SERVER + serverId,
                AuditDetails.of(
                        "serverId",
                        serverId,
                        "mode",
                        "TOOLS_SYNC",
                        "count",
                        counts.total(),
                        "added",
                        counts.added(),
                        "changed",
                        counts.changed(),
                        "missing",
                        counts.missing()),
                clock.instant()));
        return counts;
    }

    private static Duration elapsed(long startedNanos) {
        return Duration.ofNanos(System.nanoTime() - startedNanos);
    }

    private void auditTest(Principal caller, McpServer server, String category, Integer count) {
        audit.append(AuditEvent.of(
                caller.tenant(),
                caller.id(),
                TEST_ACTION,
                AuditTargets.MCP_SERVER + server.id(),
                AuditDetails.of(
                        "serverId",
                        server.id(),
                        "category",
                        category,
                        "toolCount",
                        count == null ? Integer.valueOf(0) : count),
                clock.instant()));
    }

    public static String sha256Canonical(Object value) {
        try {
            byte[] canonical = canonicalJson(value).getBytes(StandardCharsets.UTF_8);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(canonical));
        } catch (Exception failure) {
            throw new IllegalStateException("cannot hash MCP tool definition", failure);
        }
    }

    @SuppressWarnings("unchecked")
    private static String canonicalJson(Object value) {
        if (value instanceof Map<?, ?> map) {
            var sorted = new java.util.TreeMap<String, Object>();
            map.forEach((key, child) -> sorted.put(String.valueOf(key), canonicalValue(child)));
            return McpJson.write(sorted);
        }
        return McpJson.write(value);
    }

    private static Object canonicalValue(Object value) {
        if (value instanceof Map<?, ?> map) {
            var sorted = new java.util.TreeMap<String, Object>();
            map.forEach((key, child) -> sorted.put(String.valueOf(key), canonicalValue(child)));
            return sorted;
        }
        if (value instanceof List<?> list) {
            return list.stream().map(McpToolCatalogService::canonicalValue).toList();
        }
        return value;
    }

    public record ConnectionTest(
            boolean ok,
            String category,
            String protocolVersion,
            String serverName,
            String serverVersion,
            Integer toolCount,
            String message) {}
}
