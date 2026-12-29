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

import com.lightningpom.ai.controlplane.mcp.McpSensitiveData;
import com.lightningpom.ai.controlplane.mcp.McpToolEvent;
import com.lightningpom.ai.controlplane.mcp.McpToolGateway;
import com.lightningpom.ai.controlplane.mcp.McpToolNameMapper;
import com.lightningpom.ai.controlplane.mcp.client.McpTransportException;
import com.lightningpom.core.security.Principal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/** One serial, bounded server-side ReAct loop for a single user request. */
public final class AiToolLoop {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final AiClient client;
    private final McpToolGateway gateway;
    private final McpToolSchemaPolicyAdapter schemaPolicy;
    private final int maxRounds;
    private final int maxCallsTotal;
    private final int maxCallsPerRound;

    public AiToolLoop(AiClient client, McpToolGateway gateway, int maxRounds, int maxCallsTotal, int maxCallsPerRound) {
        this.client = client;
        this.gateway = gateway;
        this.schemaPolicy = new McpToolSchemaPolicyAdapter();
        this.maxRounds = maxRounds;
        this.maxCallsTotal = maxCallsTotal;
        this.maxCallsPerRound = maxCallsPerRound;
    }

    /** The original remote-only entry point, kept so existing callers and tests do not break. */
    public Result run(
            Principal caller,
            AiService.EffectiveConfig model,
            List<AiChatMessage> history,
            List<McpToolGateway.ApprovedMcpTool> approvedTools,
            Consumer<String> delta,
            Consumer<McpToolEvent> eventSink,
            ChatRunContext run) {
        List<ChatTool> tools = new ArrayList<>();
        approvedTools.forEach(tool -> tools.add(new McpChatTool(gateway, tool)));
        return runChat(caller, model, history, tools, delta, eventSink, run);
    }

    public Result runChat(
            Principal caller,
            AiService.EffectiveConfig model,
            List<AiChatMessage> history,
            List<ChatTool> chatTools,
            Consumer<String> delta,
            Consumer<McpToolEvent> eventSink,
            ChatRunContext run) {
        ToolBindings bindings = bindTools(chatTools);
        return new LoopState(history).loop(caller, model, bindings, delta, eventSink, run);
    }

    private record Bound(ChatTool tool, String internalName) {}

    private record ToolBindings(List<AiToolDefinition> definitions, List<Bound> bound) {}

    private record CallOutcome(McpToolGateway.McpToolObservation observation, boolean cancelled) {}

    private ToolBindings bindTools(List<ChatTool> chatTools) {
        McpToolNameMapper names = new McpToolNameMapper();
        List<AiToolDefinition> definitions = new ArrayList<>();
        List<Bound> bound = new ArrayList<>();
        Set<String> internalNames = new HashSet<>();
        int serverIndex = 0;
        String previousServer = null;
        for (ChatTool tool : chatTools) {
            String internalName = tool.builtin()
                    ? tool.name()
                    : names.register(
                            incrementIndex(serverIndex, tool.serverId(), previousServer), tool.serverId(), tool.name());
            if (!tool.builtin()) {
                serverIndex = serverIndexFor(tool.serverId(), previousServer, serverIndex);
                previousServer = tool.serverId();
            }
            if (!internalNames.add(internalName)) {
                throw new AiToolChatException("MCP_TOOL_NAME_CONFLICT", "tool name mapping is not unique");
            }
            definitions.add(
                    new AiToolDefinition(internalName, tool.description(), schemaPolicy.project(tool.inputSchema())));
            bound.add(new Bound(tool, internalName));
        }
        return new ToolBindings(definitions, bound);
    }

    /** One serial ReAct conversation: the message list, streamed text, counters and the tool-call rounds. */
    private final class LoopState {

        private final List<AiToolMessage> messages;
        private final StringBuilder allText = new StringBuilder();
        private int rounds;
        private int callsTotal;
        private int failures;
        private boolean cancelled;

        private LoopState(List<AiChatMessage> history) {
            messages = new ArrayList<>();
            for (AiChatMessage message : history) {
                messages.add(AiToolMessage.plain(message.role(), message.content()));
            }
        }

        private Result loop(
                Principal caller,
                AiService.EffectiveConfig model,
                ToolBindings bindings,
                Consumer<String> delta,
                Consumer<McpToolEvent> eventSink,
                ChatRunContext run) {
            while (true) {
                if (run.cancelled()) {
                    return result(true);
                }
                if (rounds >= maxRounds) {
                    throw new AiToolChatException("MCP_ROUND_LIMIT", "the model reached the maximum number of rounds");
                }
                rounds++;
                AiToolCompletion completion = client.completeWithTools(
                        model.baseUrl(),
                        model.apiKey(),
                        model.model(),
                        messages,
                        bindings.definitions(),
                        fragment -> {
                            allText.append(fragment);
                            delta.accept(fragment);
                        },
                        run);
                if (completion.toolCalls().isEmpty()) {
                    run.finish();
                    return result(false);
                }
                messages.add(AiToolMessage.assistantWithCalls(completion.content(), completion.toolCalls()));
                if (completion.toolCalls().size() > maxCallsPerRound
                        || callsTotal + completion.toolCalls().size() > maxCallsTotal) {
                    throw new AiToolChatException(
                            "MCP_TOOL_BUDGET_EXCEEDED", "the model requested too many tool calls");
                }
                runCalls(caller, bindings.bound(), completion.toolCalls(), run, eventSink);
                if (cancelled) {
                    return result(true);
                }
            }
        }

        private void runCalls(
                Principal caller,
                List<Bound> bound,
                List<AiToolCall> calls,
                ChatRunContext run,
                Consumer<McpToolEvent> eventSink) {
            for (AiToolCall call : calls) {
                if (run.cancelled()) {
                    cancelled = true;
                    return;
                }
                Bound target = resolveBound(bound, call.name());
                callsTotal++;
                CallOutcome outcome = processCall(caller, target, call, run, eventSink, callsTotal);
                if (outcome.cancelled()) {
                    cancelled = true;
                    return;
                }
                if (outcome.observation().error()) {
                    failures++;
                }
            }
        }

        private CallOutcome processCall(
                Principal caller,
                Bound target,
                AiToolCall call,
                ChatRunContext run,
                Consumer<McpToolEvent> eventSink,
                int callIndex) {
            String callId = call.id();
            String masked = maskArguments(call.arguments());
            eventSink.accept(McpToolEvent.started(
                    callId,
                    target.tool().serverId(),
                    target.tool().serverName(),
                    target.tool().name(),
                    masked));
            McpToolGateway.McpToolObservation observation;
            if (!validArguments(call.arguments())) {
                observation = new McpToolGateway.McpToolObservation(
                        "{\"error\":\"arguments must be a valid JSON object\"}",
                        "arguments must be a valid JSON object",
                        "ERROR",
                        true,
                        0);
            } else {
                try {
                    observation = target.tool().execute(caller, call.arguments(), run, callId, callIndex);
                } catch (AiStreamCancelledException failure) {
                    return new CallOutcome(null, true);
                } catch (McpTransportException | IllegalArgumentException | JacksonException failure) {
                    observation = new McpToolGateway.McpToolObservation(
                            "{\"error\":\"tool execution failed\"}", "tool execution failed", "ERROR", true, 0);
                }
            }
            eventSink.accept(target.tool().event(callId, observation.status(), masked, observation));
            messages.add(AiToolMessage.toolResult(callId, observation.content()));
            return new CallOutcome(observation, false);
        }

        private Result result(boolean isCancelled) {
            return new Result(allText.toString(), rounds, callsTotal, failures, isCancelled);
        }
    }

    private static Bound resolveBound(List<Bound> bound, String name) {
        return bound.stream()
                .filter(candidate -> candidate.internalName().equals(name))
                .findFirst()
                .orElseThrow(() -> new AiToolChatException(
                        "MCP_TOOL_NOT_ALLOWED", "the model requested a tool outside the run allowlist"));
    }

    private static int incrementIndex(int current, String serverId, String previousServer) {
        return (previousServer == null || !previousServer.equals(serverId)) ? current + 1 : current;
    }

    private static int serverIndexFor(String serverId, String previousServer, int current) {
        return incrementIndex(current, serverId, previousServer);
    }

    private static boolean validArguments(String json) {
        if (json == null || json.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 16_384) {
            return false;
        }
        try {
            return JSON.readTree(json).isObject();
        } catch (JacksonException failure) {
            return false;
        }
    }

    private static String maskArguments(String arguments) {
        return McpSensitiveData.maskJson(arguments, 16_384);
    }

    private static final class McpToolSchemaPolicyAdapter {
        private final com.lightningpom.ai.controlplane.mcp.McpToolSchemaPolicy delegate =
                new com.lightningpom.ai.controlplane.mcp.McpToolSchemaPolicy();

        java.util.Map<String, Object> project(java.util.Map<String, Object> schema) {
            return delegate.requireSupported(schema);
        }
    }

    public record Result(String text, int modelRounds, int toolCalls, int toolFailures, boolean cancelled) {}
}
