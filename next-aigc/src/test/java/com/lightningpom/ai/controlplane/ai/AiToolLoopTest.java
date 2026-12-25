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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.ai.controlplane.mcp.McpToolEvent;
import com.lightningpom.ai.controlplane.mcp.McpToolGateway;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.security.Principal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

class AiToolLoopTest {

    private static final Principal CALLER =
            new Principal(UUID.randomUUID().toString(), new TenantId(UUID.randomUUID()), java.util.Set.of());
    private static final AiService.EffectiveConfig MODEL = new AiService.EffectiveConfig(
            "model", "http://localhost", "key", false, "PROVIDER", UUID.randomUUID(), null, "p", "m", "CHAT");

    @Test
    void executesToolAndFeedsObservationBackBeforeFinalAnswer() {
        FakeAiClient ai = new FakeAiClient(
                new AiToolCompletion(
                        "", List.of(new AiToolCall("call-1", internalName(), "{\"q\":\"ops\",\"token\":\"secret\"}"))),
                new AiToolCompletion("done", List.of()));
        FakeGateway gateway = new FakeGateway();
        AiToolLoop loop = new AiToolLoop(ai, gateway, 8, 24, 8);
        List<McpToolEvent> events = new ArrayList<>();
        ChatRunContext run = new ChatRunContext("run");
        AiToolLoop.Result result = loop.run(
                CALLER,
                MODEL,
                List.of(new AiChatMessage("user", "find")),
                List.of(tool()),
                text -> {},
                events::add,
                run);

        assertEquals("done", result.text());
        assertEquals(2, result.modelRounds());
        assertEquals(1, result.toolCalls());
        assertEquals(1, gateway.calls);
        assertEquals(3, ai.messagesSeen.getLast().size());
        assertEquals("tool", ai.messagesSeen.getLast().getLast().role());
        assertEquals("call-1", ai.messagesSeen.getLast().getLast().toolCallId());
        assertEquals(2, events.size());
        assertTrue(events.getFirst().argumentsMasked().contains("***"));
        assertTrue(!events.getFirst().argumentsMasked().contains("secret"));
        assertTrue(run.finished());
    }

    @Test
    void invalidArgumentsDoNotReachGatewayAndAreReturnedToModel() {
        FakeAiClient ai = new FakeAiClient(
                new AiToolCompletion("", List.of(new AiToolCall("call-1", internalName(), "not-json"))),
                new AiToolCompletion("corrected", List.of()));
        FakeGateway gateway = new FakeGateway();
        AiToolLoop loop = new AiToolLoop(ai, gateway, 8, 24, 8);
        AiToolLoop.Result result = loop.run(
                CALLER,
                MODEL,
                List.of(new AiChatMessage("user", "find")),
                List.of(tool()),
                text -> {},
                event -> {},
                new ChatRunContext("run"));
        assertEquals(0, gateway.calls);
        assertEquals(1, result.toolFailures());
        assertEquals("corrected", result.text());
        assertTrue(ai.messagesSeen.getLast().getLast().content().contains("valid JSON object"));
    }

    @Test
    void enforcesRoundLimit() {
        FakeAiClient ai =
                new FakeAiClient(new AiToolCompletion("", List.of(new AiToolCall("c", internalName(), "{}"))));
        AiToolLoop loop = new AiToolLoop(ai, new FakeGateway(), 1, 24, 8);
        try {
            loop.run(
                    CALLER,
                    MODEL,
                    List.of(new AiChatMessage("user", "x")),
                    List.of(tool()),
                    text -> {},
                    event -> {},
                    new ChatRunContext("run"));
            throw new AssertionError("round limit should fail");
        } catch (AiToolChatException expected) {
            assertEquals("MCP_ROUND_LIMIT", expected.code());
        }
    }

    @Test
    void builtinToolsKeepTheirOwnNameAndCarryTheBuiltinServerIdentity() {
        FakeAiClient ai = new FakeAiClient(
                new AiToolCompletion("", List.of(new AiToolCall("call-1", "kb_search", "{\"query\":\"ops\"}"))),
                new AiToolCompletion("done", List.of()));
        FakeGateway gateway = new FakeGateway();
        AiToolLoop loop = new AiToolLoop(ai, gateway, 8, 24, 8);
        List<McpToolEvent> events = new ArrayList<>();

        AiToolLoop.Result result = loop.runChat(
                CALLER,
                MODEL,
                List.of(new AiChatMessage("user", "find")),
                List.of(new BuiltinTool()),
                text -> {},
                events::add,
                new ChatRunContext("run"));

        assertEquals("done", result.text());
        assertEquals(0, gateway.calls, "a built-in tool must not be routed through the MCP gateway");
        assertTrue(ai.toolNames.stream().allMatch("kb_search"::equals), "built-in names skip the mapper");
        assertEquals(2, events.size());
        assertEquals("RUNNING", events.getFirst().status());
        assertEquals("builtin", events.getFirst().serverId());
        assertEquals("Knowledge base", events.getFirst().serverName());
        assertEquals("kb_search", events.getFirst().toolName());
        assertEquals("OK", events.getLast().status());
        assertEquals("builtin", events.getLast().serverId());
        assertEquals("Knowledge base", events.getLast().serverName());
        assertEquals("kb_search", events.getLast().toolName());
    }

    @Test
    void theLegacyApprovedToolOverloadStillRunsThroughTheMapper() {
        FakeAiClient ai = new FakeAiClient(
                new AiToolCompletion("", List.of(new AiToolCall("call-1", internalName(), "{}"))),
                new AiToolCompletion("done", List.of()));
        FakeGateway gateway = new FakeGateway();
        AiToolLoop loop = new AiToolLoop(ai, gateway, 8, 24, 8);
        List<McpToolEvent> events = new ArrayList<>();

        AiToolLoop.Result result = loop.run(
                CALLER,
                MODEL,
                List.of(new AiChatMessage("user", "find")),
                List.of(tool()),
                text -> {},
                events::add,
                new ChatRunContext("run"));

        assertEquals("done", result.text());
        assertEquals(1, gateway.calls);
        assertTrue(ai.toolNames.getFirst().startsWith("mcp_s1_"), "remote names still go through the mapper");
        assertEquals(SERVER_ID.toString(), events.getFirst().serverId());
        assertEquals("server", events.getFirst().serverName());
        assertEquals("remote", events.getFirst().toolName());
        assertEquals(SERVER_ID.toString(), events.getLast().serverId());
        assertEquals("server", events.getLast().serverName());
    }

    private static final UUID SERVER_ID = UUID.randomUUID();

    private static String internalName() {
        return new com.lightningpom.ai.controlplane.mcp.McpToolNameMapper().register(1, SERVER_ID.toString(), "remote");
    }

    private static McpToolGateway.ApprovedMcpTool tool() {
        return new McpToolGateway.ApprovedMcpTool(
                SERVER_ID,
                "server",
                UUID.randomUUID(),
                "remote",
                "description",
                Map.of("type", "object", "properties", Map.of()),
                "hash");
    }

    private static final class FakeAiClient implements AiClient {
        private final List<AiToolCompletion> responses;
        private final List<List<AiToolMessage>> messagesSeen = new ArrayList<>();
        private final List<String> toolNames = new ArrayList<>();
        private int index;

        private FakeAiClient(AiToolCompletion... responses) {
            this.responses = List.of(responses);
        }

        @Override
        public String complete(
                String base,
                String key,
                String model,
                List<AiChatMessage> messages,
                boolean structured,
                Consumer<String> delta) {
            throw new UnsupportedOperationException();
        }

        @Override
        public AiToolCompletion completeWithTools(
                String base,
                String key,
                String model,
                List<AiToolMessage> messages,
                List<AiToolDefinition> tools,
                Consumer<String> delta,
                AiStreamControl control) {
            messagesSeen.add(List.copyOf(messages));
            tools.forEach(definition -> toolNames.add(definition.name()));
            AiToolCompletion response = responses.get(Math.min(index++, responses.size() - 1));
            response.content().chars().forEach(ch -> delta.accept(String.valueOf((char) ch)));
            return response;
        }
    }

    private static final class BuiltinTool implements ChatTool {
        @Override
        public String name() {
            return "kb_search";
        }

        @Override
        public String description() {
            return "built-in knowledge search";
        }

        @Override
        public Map<String, Object> inputSchema() {
            return Map.of("type", "object", "properties", Map.of());
        }

        @Override
        public String serverId() {
            return "builtin";
        }

        @Override
        public String serverName() {
            return "Knowledge base";
        }

        @Override
        public boolean builtin() {
            return true;
        }

        @Override
        public McpToolGateway.McpToolObservation execute(
                Principal caller, String argumentsJson, ChatRunContext run, String callId, int callIndex) {
            return new McpToolGateway.McpToolObservation("{\"ok\":true}", "ok", "OK", false, 0);
        }
    }

    private static final class FakeGateway implements McpToolGateway {
        private int calls;

        @Override
        public List<ApprovedMcpTool> loadApproved(Principal caller, List<UUID> serverIds) {
            return List.of();
        }

        @Override
        public McpToolObservation execute(
                Principal caller,
                ApprovedMcpTool tool,
                String argumentsJson,
                ChatRunContext run,
                String callId,
                int callIndex) {
            calls++;
            return new McpToolObservation("{\"ok\":true}", "ok", "OK", false, 5);
        }
    }
}
