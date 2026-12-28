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

import com.lightningpom.core.failure.Failures;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.stream.Stream;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * JDK HttpClient plus Jackson, speaking just the slice of OpenAI-compatible chat completions this platform
 * needs. No framework is pulled in: the protocol is small, append-only on our side, and the streaming parser
 * has to be explicit about what it forwards to a browser.
 */
public final class OpenAiCompatibleAiClient implements AiClient {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final HttpClient http;
    private final Duration timeout;

    public OpenAiCompatibleAiClient(HttpClient http, Duration timeout) {
        this.http = http;
        this.timeout = timeout;
    }

    @Override
    public String complete(
            String baseUrl,
            String apiKey,
            String model,
            List<AiChatMessage> chatMessages,
            boolean structured,
            Consumer<String> delta) {
        HttpRequest request = chatRequest(endpoint(baseUrl), apiKey, request(model, chatMessages, structured));
        HttpResponse<Stream<String>> response = sendForLines(request);
        if (response.statusCode() != 200) {
            throw new IllegalStateException("the model endpoint answered " + response.statusCode());
        }
        StringBuilder answer = new StringBuilder();
        // Closing the line stream also closes the upstream HTTP response. A browser disconnect makes the delta
        // consumer throw, so this try-with-resources stops reading and billing the remaining model completion.
        try (Stream<String> lines = response.body()) {
            lines.forEach(line -> {
                Map<?, ?> fragment = OpenAiStreamEvents.deltaOf(line);
                if (fragment != null && fragment.get("content") instanceof String text && !text.isEmpty()) {
                    answer.append(text);
                    delta.accept(text);
                }
            });
        }
        return answer.toString();
    }

    @Override
    public AiToolCompletion completeWithTools(
            String baseUrl,
            String apiKey,
            String model,
            List<AiToolMessage> chatMessages,
            List<AiToolDefinition> toolDefinitions,
            Consumer<String> delta,
            AiStreamControl control) {
        HttpRequest request =
                chatRequest(endpoint(baseUrl), apiKey, toolRequestBody(model, chatMessages, toolDefinitions));

        AtomicReference<CompletableFuture<HttpResponse<Stream<String>>>> futureRef = new AtomicReference<>();
        AtomicReference<Stream<String>> linesRef = new AtomicReference<>();
        AutoCloseable cancellation = () -> {
            CompletableFuture<HttpResponse<Stream<String>>> future = futureRef.get();
            if (future != null) {
                future.cancel(true);
            }
            Stream<String> lines = linesRef.get();
            if (lines != null) {
                lines.close();
            }
        };
        control.registerCancellation(cancellation);
        if (control.cancelled()) {
            closeQuietly(linesRef, futureRef);
            throw new AiStreamCancelledException();
        }

        StringBuilder answer = new StringBuilder();
        OpenAiToolCallAccumulator calls = new OpenAiToolCallAccumulator();
        try {
            CompletableFuture<HttpResponse<Stream<String>>> future =
                    http.sendAsync(request, HttpResponse.BodyHandlers.ofLines());
            futureRef.set(future);
            HttpResponse<Stream<String>> response = awaitResponse(future, control);
            if (control.cancelled()) {
                response.body().close();
                throw new AiStreamCancelledException();
            }
            if (response.statusCode() != 200) {
                response.body().close();
                throw new IllegalStateException("the model endpoint answered " + response.statusCode());
            }
            linesRef.set(response.body());
            try (Stream<String> lines = response.body()) {
                lines.forEach(line -> consumeToolLine(line, control, delta, answer, calls));
            }
            if (control.cancelled()) {
                throw new AiStreamCancelledException();
            }
            return new AiToolCompletion(answer.toString(), uniqueCalls(calls));
        } catch (AiStreamCancelledException failure) {
            throw failure;
        } catch (JacksonException | IllegalStateException failure) {
            if (control.cancelled()) {
                throw new AiStreamCancelledException(failure);
            }
            return Failures.rethrow(failure);
        } finally {
            futureRef.set(null);
            linesRef.set(null);
        }
    }

    private static void consumeToolLine(
            String line,
            AiStreamControl control,
            Consumer<String> delta,
            StringBuilder answer,
            OpenAiToolCallAccumulator calls) {
        if (control.cancelled()) {
            throw new AiStreamCancelledException();
        }
        Map<?, ?> fragment = OpenAiStreamEvents.deltaOf(line);
        if (fragment == null) {
            return;
        }
        if (fragment.get("content") instanceof String text && !text.isEmpty()) {
            answer.append(text);
            delta.accept(text);
        }
        if (fragment.get("tool_calls") instanceof List<?> toolCalls) {
            calls.accept(toolCalls);
        }
    }

    private static HttpResponse<Stream<String>> awaitResponse(
            CompletableFuture<HttpResponse<Stream<String>>> future, AiStreamControl control) {
        try {
            return future.join();
        } catch (CancellationException | CompletionException failure) {
            if (control.cancelled() || failure.getCause() instanceof CancellationException) {
                throw new AiStreamCancelledException(failure);
            }
            return Failures.rethrow(failure);
        }
    }

    private static List<AiToolCall> uniqueCalls(OpenAiToolCallAccumulator calls) {
        List<AiToolCall> completeCalls = calls.complete();
        Set<String> ids = new HashSet<>();
        for (AiToolCall call : completeCalls) {
            if (!ids.add(call.id())) {
                throw new IllegalStateException("model returned duplicate tool-call ids");
            }
        }
        return completeCalls;
    }

    private static Map<String, Object> toolRequestBody(
            String model, List<AiToolMessage> chatMessages, List<AiToolDefinition> toolDefinitions) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", model);
        body.put("stream", true);
        body.put("messages", toolMessages(chatMessages));
        body.put(
                "tools",
                toolDefinitions.stream()
                        .map(OpenAiCompatibleAiClient::toolDefinition)
                        .toList());
        body.put("tool_choice", "auto");
        return body;
    }

    private static Map<String, Object> toolDefinition(AiToolDefinition definition) {
        return Map.of(
                "type",
                "function",
                "function",
                Map.of(
                        "name", definition.name(),
                        "description", definition.description() == null ? "" : definition.description(),
                        "parameters", definition.parameters()));
    }

    private HttpRequest chatRequest(URI endpoint, String apiKey, Map<String, Object> body) {
        return HttpRequest.newBuilder(endpoint)
                .timeout(timeout)
                .header("Authorization", "Bearer " + apiKey)
                .header("Content-Type", "application/json")
                .header("Accept", "text/event-stream")
                .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body)))
                .build();
    }

    private HttpResponse<Stream<String>> sendForLines(HttpRequest request) {
        try {
            return http.send(request, HttpResponse.BodyHandlers.ofLines());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("the model call was interrupted", interrupted);
        } catch (IOException failure) {
            throw new IllegalStateException("the model endpoint could not be reached", failure);
        }
    }

    private static void closeQuietly(
            AtomicReference<Stream<String>> lines,
            AtomicReference<CompletableFuture<HttpResponse<Stream<String>>>> future) {
        Stream<String> stream = lines.get();
        if (stream != null) {
            stream.close();
        }
        CompletableFuture<HttpResponse<Stream<String>>> pending = future.get();
        if (pending != null) {
            pending.cancel(true);
        }
    }

    private static URI endpoint(String baseUrl) {
        URI endpoint = URI.create(baseUrl.replaceAll("/+$", "") + "/chat/completions");
        if (!endpoint.getScheme().equalsIgnoreCase("https")
                && !endpoint.getHost().equals("localhost")
                && !endpoint.getHost().equals("127.0.0.1")) {
            throw new IllegalStateException("the model endpoint must be https or loopback");
        }
        return endpoint;
    }

    static List<Map<String, Object>> toolMessages(List<AiToolMessage> messages) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (AiToolMessage message : messages) {
            out.add(toolMessage(message));
        }
        return out;
    }

    private static Map<String, Object> toolMessage(AiToolMessage message) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("role", message.role());
        // OpenAI requires content to be present on assistant tool-call messages even when null.
        item.put("content", toolContent(message));
        if (!message.toolCalls().isEmpty()) {
            item.put("tool_calls", toolCalls(message.toolCalls()));
        }
        if ("tool".equals(message.role())) {
            item.put("tool_call_id", requiredToolCallId(message.toolCallId()));
        }
        return item;
    }

    private static Object toolContent(AiToolMessage message) {
        if (message.content() != null && !message.content().isEmpty()) {
            return message.content();
        }
        return message.toolCalls().isEmpty() ? "" : null;
    }

    private static List<Map<String, Object>> toolCalls(List<AiToolCall> calls) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (AiToolCall call : calls) {
            out.add(Map.of(
                    "id", call.id(),
                    "type", "function",
                    "function", Map.of("name", call.name(), "arguments", call.arguments())));
        }
        return out;
    }

    private static String requiredToolCallId(String toolCallId) {
        if (toolCallId == null || toolCallId.isBlank()) {
            throw new IllegalArgumentException("a tool message needs toolCallId");
        }
        return toolCallId;
    }

    @Override
    public void probeEmbedding(String baseUrl, String apiKey, String model) {
        URI endpoint = URI.create(baseUrl.replaceAll("/+$", "") + "/embeddings");
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", model);
        body.put("input", "ping");
        HttpRequest request = HttpRequest.newBuilder(endpoint)
                .timeout(timeout)
                .header("Authorization", "Bearer " + apiKey)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body)))
                .build();
        try {
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                throw new IllegalStateException("the embedding endpoint answered " + response.statusCode());
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("the embedding probe was interrupted", interrupted);
        } catch (IOException failure) {
            throw new IllegalStateException("the embedding endpoint could not be reached", failure);
        }
    }

    private static Map<String, Object> request(String model, List<AiChatMessage> chatMessages, boolean structured) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", model);
        body.put("stream", true);
        List<Map<String, String>> messages = new ArrayList<>();
        for (AiChatMessage message : chatMessages) {
            messages.add(Map.of("role", message.role(), "content", message.content()));
        }
        body.put("messages", messages);
        if (structured) {
            body.put("response_format", Map.of("type", "json_schema", "json_schema", strictSchema()));
        }
        return body;
    }

    private static Map<String, Object> strictSchema() {
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", Map.of("answer", Map.of("type", "string")));
        schema.put("required", List.of("answer"));
        schema.put("additionalProperties", false);
        Map<String, Object> wrapper = new LinkedHashMap<>();
        wrapper.put("name", "lightningpom_answer");
        wrapper.put("strict", true);
        wrapper.put("schema", schema);
        return wrapper;
    }
}
