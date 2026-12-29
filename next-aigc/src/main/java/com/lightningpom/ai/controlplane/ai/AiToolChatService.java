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
package com.lightningpom.ai.controlplane.ai;

import com.lightningpom.ai.controlplane.mcp.McpToolEvent;
import com.lightningpom.ai.controlplane.mcp.McpToolGateway;
import com.lightningpom.core.security.Principal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

/** Prepares a tool-enabled chat before SSE starts and records exactly one aggregate AI audit per request. */
public final class AiToolChatService {

    private static final int MAX_TOOLS = 50;

    private final AiService ai;
    private final McpToolGateway gateway;
    private final AiToolLoop loop;

    public AiToolChatService(AiService ai, McpToolGateway gateway, AiToolLoop loop) {
        this.ai = ai;
        this.gateway = gateway;
        this.loop = loop;
    }

    /** The original remote-only entry point, kept for callers that predate built-in tools. */
    public Prepared prepare(Principal caller, String modelId, List<UUID> serverIds, boolean structured) {
        if (serverIds == null || serverIds.isEmpty()) {
            throw new AiToolChatException("MCP_SERVER_REQUIRED", "at least one MCP server is required");
        }
        return prepare(caller, modelId, serverIds, List.of(), structured);
    }

    public Prepared prepare(
            Principal caller, String modelId, List<UUID> serverIds, List<ChatTool> builtinTools, boolean structured) {
        List<UUID> servers = serverIds == null ? List.of() : serverIds;
        List<ChatTool> builtins = builtinTools == null ? List.of() : builtinTools;
        requireSelectableTools(servers, builtins, structured);
        AiService.EffectiveConfig model = ai.resolveToolChat(caller, modelId);
        return new Prepared(model, List.copyOf(loadTools(caller, servers, builtins)));
    }

    private static void requireSelectableTools(List<UUID> servers, List<ChatTool> builtins, boolean structured) {
        if (servers.size() > 1) {
            throw new AiToolChatException("MCP_SERVER_LIMIT", "P0 supports one MCP server per chat");
        }
        if (servers.isEmpty() && builtins.isEmpty()) {
            throw new AiToolChatException("TOOL_SELECTION_REQUIRED", "at least one tool is required");
        }
        if (structured && (!servers.isEmpty() || !builtins.isEmpty())) {
            throw new AiToolChatException(
                    "STRUCTURED_WITH_TOOLS_UNSUPPORTED", "structured answers cannot be combined with tools");
        }
    }

    private List<ChatTool> loadTools(Principal caller, List<UUID> servers, List<ChatTool> builtins) {
        List<ChatTool> tools = new ArrayList<>();
        if (!servers.isEmpty()) {
            List<McpToolGateway.ApprovedMcpTool> remote = gateway.loadApproved(caller, servers);
            if (remote.isEmpty()) {
                throw new AiToolChatException(
                        "NO_APPROVED_MCP_TOOLS", "the selected MCP server has no approved read-only tools");
            }
            remote.forEach(tool -> tools.add(new McpChatTool(gateway, tool)));
        }
        tools.addAll(builtins);
        if (tools.size() > MAX_TOOLS) {
            throw new AiToolChatException(
                    "TOO_MANY_APPROVED_MCP_TOOLS", "the selected tools exceed the per-chat limit");
        }
        return tools;
    }

    public AiToolLoop.Result execute(
            Principal caller,
            Prepared prepared,
            List<AiChatMessage> history,
            Consumer<String> delta,
            Consumer<McpToolEvent> events,
            ChatRunContext run) {
        long started = System.nanoTime();
        String status = "FAILED";
        AiToolLoop.Result result = null;
        try {
            result = loop.runChat(caller, prepared.model(), history, prepared.tools(), delta, events, run);
            status = result.cancelled() ? "CANCELLED" : "OK";
            return result;
        } catch (AiStreamCancelledException cancelled) {
            status = "CANCELLED";
            result = new AiToolLoop.Result("", 0, 0, 0, true);
            throw cancelled;
        } finally {
            int rounds = result == null ? 0 : result.modelRounds();
            int calls = result == null ? 0 : result.toolCalls();
            int failures = result == null ? 0 : result.toolFailures();
            boolean cancelled = result != null && result.cancelled() || "CANCELLED".equals(status);
            int chars = result == null ? 0 : result.text().length();
            ai.recordToolChat(
                    caller,
                    prepared.model(),
                    status,
                    new ToolChatAudit(
                            rounds, calls, failures, cancelled, chars, (System.nanoTime() - started) / 1_000_000));
        }
    }

    public record Prepared(AiService.EffectiveConfig model, List<ChatTool> tools) {}
}
