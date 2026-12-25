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

import com.lightningpom.ai.controlplane.ai.AiStreamCancelledException;
import com.lightningpom.ai.controlplane.ai.ChatRunContext;
import com.lightningpom.ai.controlplane.mcp.client.McpToolResult;
import com.lightningpom.ai.controlplane.mcp.client.McpTransportException;
import com.lightningpom.ai.controlplane.mcp.client.RemoteMcpCall;
import com.lightningpom.ai.controlplane.mcp.client.RemoteMcpClient;
import com.lightningpom.ai.core.mcp.McpServerStore;
import com.lightningpom.ai.core.mcp.McpServerTool;
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.mcp.McpServer;
import com.lightningpom.core.security.Principal;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;

/** Rechecks authorization/review immediately before every external call and writes safe audit data. */
@Service
public final class JdbcMcpToolGateway implements McpToolGateway {

    public static final String INVOKE_ACTION = "mcp.tool.invoke";

    private final McpServerService servers;
    private final McpServerStore store;
    private final McpClientProvider provider;
    private final McpToolSchemaPolicy schemaPolicy;
    private final McpClientMetrics metrics;
    private final AuditRecorder audit;
    private final Clock clock;

    public JdbcMcpToolGateway(
            McpServerService servers,
            McpServerStore store,
            McpClientProvider provider,
            McpToolSchemaPolicy schemaPolicy,
            McpClientMetrics metrics,
            AuditRecorder audit,
            Clock clock) {
        this.servers = servers;
        this.store = store;
        this.provider = provider;
        this.schemaPolicy = schemaPolicy;
        this.metrics = metrics;
        this.audit = audit;
        this.clock = clock;
    }

    @Override
    public List<ApprovedMcpTool> loadApproved(Principal caller, List<UUID> serverIds) {
        servers.requireUse(caller);
        List<ApprovedMcpTool> out = new ArrayList<>();
        for (UUID serverId : serverIds) {
            McpServer server = servers.find(caller, serverId);
            if (!server.enabled()) {
                throw new IllegalArgumentException("the selected MCP server is disabled");
            }
            for (McpServerTool tool : store.listTools(caller.tenant(), serverId, true)) {
                schemaPolicy.requireSupported(McpJson.read(tool.inputSchemaJson(), Map.class));
                out.add(new ApprovedMcpTool(
                        server.id(),
                        server.name(),
                        tool.id(),
                        tool.name(),
                        tool.description(),
                        McpJson.read(tool.inputSchemaJson(), Map.class),
                        tool.definitionSha256()));
            }
        }
        return List.copyOf(out);
    }

    @Override
    public McpToolObservation execute(
            Principal caller,
            ApprovedMcpTool approved,
            String argumentsJson,
            ChatRunContext run,
            String callId,
            int callIndex) {
        servers.requireUse(caller);
        McpServer server = servers.find(caller, approved.serverId());
        McpServerTool current = store.findTool(caller.tenant(), server.id(), approved.toolId())
                .orElseThrow(() -> new IllegalArgumentException("MCP tool disappeared"));
        if (!server.enabled()
                || !current.approvedAndCurrent()
                || !current.definitionSha256().equals(approved.definitionSha256())) {
            throw new IllegalArgumentException("MCP tool approval is no longer current");
        }
        long started = System.nanoTime();
        String status = "OK";
        String errorCategory = null;
        try (McpClientProvider.Lease lease = provider.acquire(caller, server)) {
            RemoteMcpClient client = lease.client();
            Map<String, Object> arguments = McpJson.read(argumentsJson, Map.class);
            RemoteMcpCall call = client.newCall(current.name(), arguments);
            run.registerCancellation(call);
            if (run.cancelled()) {
                call.cancel();
                throw new AiStreamCancelledException();
            }
            McpToolResult result = client.callTool(call);
            status = run.cancelled() ? "CANCELLED" : result.error() ? "ERROR" : "OK";
            if (result.error()) {
                errorCategory = result.rpcErrorCode() == null ? "TOOL_ERROR" : result.rpcErrorCode();
            }
            return new McpToolObservation(
                    result.text(),
                    McpSensitiveData.maskExcerpt(result.excerptMasked(), 2_000),
                    status,
                    result.error(),
                    millis(started));
        } catch (AiStreamCancelledException
                | McpTransportException
                | IllegalArgumentException
                | JacksonException failure) {
            status = failure instanceof AiStreamCancelledException ? "CANCELLED" : "ERROR";
            errorCategory = failure.getClass().getSimpleName();
            if ("CANCELLED".equals(status)) {
                throw failure;
            }
            return new McpToolObservation(
                    "{\"error\":\"MCP tool execution failed\"}",
                    "MCP tool execution failed",
                    status,
                    true,
                    millis(started));
        } finally {
            metrics.toolCall(server.id(), status);
            audit(caller, server, current, run.runId(), callIndex, status, errorCategory, started);
        }
    }

    private void audit(
            Principal caller,
            McpServer server,
            McpServerTool tool,
            String runId,
            int callIndex,
            String status,
            String errorCategory,
            long started) {
        String details = AuditDetails.of(
                "serverId",
                server.id(),
                "tool",
                tool.name(),
                "runId",
                runId,
                "callIndex",
                callIndex,
                "status",
                status,
                "millis",
                millis(started));
        audit.append(AuditEvent.of(
                caller.tenant(),
                caller.id(),
                INVOKE_ACTION,
                AuditTargets.MCP_SERVER + server.id(),
                details,
                clock.instant()));
    }

    private static long millis(long started) {
        return (System.nanoTime() - started) / 1_000_000;
    }
}
