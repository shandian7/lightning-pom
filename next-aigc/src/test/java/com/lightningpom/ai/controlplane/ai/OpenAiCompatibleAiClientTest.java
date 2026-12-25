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

class OpenAiCompatibleAiClientTest {

    @Test
    void parsesSseDeltasAndSendsAStrictSchemaWhenAsked() throws IOException {
        AtomicReference<String> requestBody = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            requestBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] payload = ("data: {\"choices\":[{\"delta\":{\"content\":\"{\\\"answer\\\":\\\"\"}}]}\n"
                            + "data: {\"choices\":[{\"delta\":{\"content\":\"ok\\\"}\"}}]}\n"
                            + "data: [DONE]\n")
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(200, payload.length);
            exchange.getResponseBody().write(payload);
            exchange.close();
        });
        server.start();
        try {
            OpenAiCompatibleAiClient client =
                    new OpenAiCompatibleAiClient(HttpClient.newBuilder().build(), Duration.ofSeconds(5));
            List<String> deltas = new ArrayList<>();
            String answer = client.complete(
                    "http://127.0.0.1:" + server.getAddress().getPort() + "/v1",
                    "test-key",
                    "test-model",
                    "hello",
                    true,
                    deltas::add);

            assertEquals("{\"answer\":\"ok\"}", answer);
            assertEquals(2, deltas.size());
            String body = requestBody.get();
            assertTrue(body.contains("\"stream\":true"));
            assertTrue(body.contains("\"strict\":true"));
            assertTrue(body.contains("\"additionalProperties\":false"));
            assertTrue(body.contains("\"test-model\""));
        } finally {
            server.stop(0);
        }
    }
}
