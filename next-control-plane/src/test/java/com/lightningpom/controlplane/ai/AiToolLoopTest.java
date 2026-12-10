package com.lightningpom.controlplane.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.controlplane.mcp.McpToolEvent;
import com.lightningpom.controlplane.mcp.McpToolGateway;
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

    private static final UUID SERVER_ID = UUID.randomUUID();

    private static String internalName() {
        return new com.lightningpom.controlplane.mcp.McpToolNameMapper().register(1, SERVER_ID.toString(), "remote");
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
            AiToolCompletion response = responses.get(Math.min(index++, responses.size() - 1));
            response.content().chars().forEach(ch -> delta.accept(String.valueOf((char) ch)));
            return response;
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
