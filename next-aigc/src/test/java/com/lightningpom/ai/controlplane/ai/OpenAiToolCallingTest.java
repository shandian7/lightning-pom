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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class OpenAiToolCallingTest {

    @Test
    void accumulatesToolCallFragmentsAndSendsPriorToolObservations() throws IOException {
        AtomicReference<String> requestBody = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            requestBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            String payload = String.join(
                    "\n",
                    "data: {\"choices\":[{\"delta\":{\"content\":\"I will check.\",\"tool_calls\":[{\"index\":0,\"id\":\"call-1\",\"type\":\"function\",\"function\":{\"name\":\"mcp_s1_list_ab12cd34ef56\",\"arguments\":\"{\\\"q\\\"\"}}]}}]}",
                    "data: {\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"function\":{\"arguments\":\":\\\"ops\\\"}\"}}]}}]}",
                    "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"tool_calls\"}]}",
                    "data: [DONE]",
                    "");
            byte[] bytes = payload.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        try {
            OpenAiCompatibleAiClient client =
                    new OpenAiCompatibleAiClient(HttpClient.newHttpClient(), Duration.ofSeconds(5));
            List<AiToolMessage> messages = List.of(
                    AiToolMessage.plain("user", "find ops"),
                    AiToolMessage.assistantWithCalls("", List.of(new AiToolCall("call-0", "old_tool", "{}"))),
                    AiToolMessage.toolResult("call-0", "old observation"));
            List<String> text = new ArrayList<>();
            AiToolCompletion completion = client.completeWithTools(
                    "http://127.0.0.1:" + server.getAddress().getPort() + "/v1",
                    "key",
                    "chat-model",
                    messages,
                    List.of(new AiToolDefinition(
                            "mcp_s1_list_ab12cd34ef56",
                            "List ops",
                            java.util.Map.of("type", "object", "properties", java.util.Map.of()))),
                    text::add,
                    AiStreamControl.NONE);

            assertEquals("I will check.", completion.content());
            assertEquals(List.of("I will check."), text);
            assertEquals(1, completion.toolCalls().size());
            AiToolCall call = completion.toolCalls().getFirst();
            assertEquals("call-1", call.id());
            assertEquals("mcp_s1_list_ab12cd34ef56", call.name());
            assertEquals("{\"q\":\"ops\"}", call.arguments());

            String sent = requestBody.get();
            assertTrue(sent.contains("\"tool_choice\":\"auto\""));
            assertTrue(sent.contains("\"tool_call_id\":\"call-0\""));
            assertTrue(sent.contains("\"role\":\"tool\""));
            assertTrue(sent.contains("\"tool_calls\""));
            assertTrue(sent.contains("\"parameters\""));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void assistantToolCallContentIsNullRatherThanAnEmptyString() {
        List<java.util.Map<String, Object>> messages = OpenAiCompatibleAiClient.toolMessages(
                List.of(AiToolMessage.assistantWithCalls("", List.of(new AiToolCall("c1", "tool", "{}")))));
        assertNull(messages.getFirst().get("content"));
    }
}
