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
package com.lightningpom.ai.controlplane.kb;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.ai.controlplane.ai.AiProperties;
import com.lightningpom.ai.core.kb.KbEmbedding;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.variable.TenantVariableResolver;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class OpenAiCompatibleKbEmbedderTest {

    @Test
    void asksForTheStoredWidthAndParsesTheReturnedVector() throws IOException {
        AtomicReference<String> requestBody = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/embeddings", exchange -> {
            requestBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] payload = response().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, payload.length);
            exchange.getResponseBody().write(payload);
            exchange.close();
        });
        server.start();
        String base = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
        try {
            OpenAiCompatibleKbEmbedder embedder = new OpenAiCompatibleKbEmbedder(
                    properties(base),
                    tenant -> Map.of(
                            AiProperties.API_KEY_VARIABLE,
                            "sk-test",
                            AiProperties.BASE_URL_VARIABLE,
                            base,
                            AiProperties.EMBEDDING_MODEL_VARIABLE,
                            "text-embedding-3-small"),
                    HttpClient.newBuilder().build(),
                    Duration.ofSeconds(5));

            float[] vector = embedder.embed(TenantId.STANDALONE, "backup disk full");

            assertEquals(KbEmbedding.DIMENSIONS, vector.length);
            assertEquals(1f, vector[0], 0.0001f);
            assertTrue(requestBody.get().contains("\"dimensions\":256"));
            assertTrue(requestBody.get().contains("\"model\":\"text-embedding-3-small\""));
            assertTrue(requestBody.get().contains("\"input\":\"backup disk full\""));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void refusesAnEmbeddingModelOutsideTheAllowlist() {
        OpenAiCompatibleKbEmbedder embedder = new OpenAiCompatibleKbEmbedder(
                properties("http://127.0.0.1:1/v1"),
                tenant -> Map.of(
                        AiProperties.API_KEY_VARIABLE,
                        "sk-test",
                        AiProperties.EMBEDDING_MODEL_VARIABLE,
                        "not-on-the-list"),
                HttpClient.newBuilder().build(),
                Duration.ofSeconds(1));

        assertThrows(IllegalStateException.class, () -> embedder.embed(TenantId.STANDALONE, "anything"));
    }

    @Test
    void refusesWhenTheTenantHasNoKey() {
        OpenAiCompatibleKbEmbedder embedder = new OpenAiCompatibleKbEmbedder(
                properties("http://127.0.0.1:1/v1"),
                TenantVariableResolver.NONE,
                HttpClient.newBuilder().build(),
                Duration.ofSeconds(1));

        assertThrows(IllegalStateException.class, () -> embedder.embed(TenantId.STANDALONE, "anything"));
    }

    /**
     * The embedding call carries the tenant's API key, so a plain-http endpoint is only acceptable when it is
     * this machine. A public host over http would put the key on the wire in clear text.
     */
    @Test
    void refusesAPlainTextEndpointThatIsNotLoopback() {
        String endpoint = "http://203.0.113.10/v1";
        OpenAiCompatibleKbEmbedder embedder = new OpenAiCompatibleKbEmbedder(
                properties(endpoint),
                tenant -> Map.of(
                        AiProperties.API_KEY_VARIABLE,
                        "sk-test",
                        AiProperties.BASE_URL_VARIABLE,
                        endpoint,
                        AiProperties.EMBEDDING_MODEL_VARIABLE,
                        "text-embedding-3-small"),
                HttpClient.newBuilder().build(),
                Duration.ofSeconds(1));

        IllegalStateException refused =
                assertThrows(IllegalStateException.class, () -> embedder.embed(TenantId.STANDALONE, "anything"));
        assertTrue(refused.getMessage().contains("https or loopback"), refused.getMessage());
    }

    private static AiProperties properties(String baseUrl) {
        // Only the timeout is deployment config now; the endpoint under test comes from the
        // tenant variables, so no defaults are passed here.
        return new AiProperties(30);
    }

    private static String response() {
        StringBuilder embedding = new StringBuilder("[");
        for (int i = 0; i < KbEmbedding.DIMENSIONS; i++) {
            if (i > 0) {
                embedding.append(',');
            }
            embedding.append(i == 0 ? 1 : 0);
        }
        return "{\"data\":[{\"embedding\":" + embedding.append("]}]}");
    }
}
