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
package com.lightningpom.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.client.execution.RemoteDockerGateway;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.platform.controlplane.security.InternalServiceAudiences;
import com.lightningpom.platform.controlplane.security.InternalServiceAuth;
import com.lightningpom.platform.controlplane.security.InternalServiceClientBuilders;
import com.lightningpom.platform.controlplane.security.InternalServiceTokenFilter;
import com.lightningpom.platform.controlplane.security.InternalServiceTokens;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

/** The outbound signer and the raw SSE transport both stamp verifiable tokens for their exact request. */
class InternalServiceAuthWireTest {

    private static final String SECRET = "wire-secret";
    private static final String ISSUER = "lightningpom-identity-access";

    @Test
    void restClientCallsCarryASignedTokenForTheirTargetAndPath() throws IOException {
        AtomicReference<String> header = new AtomicReference<>();
        AtomicReference<InternalServiceTokens.Verification> verification = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/internal/echo", exchange -> {
            header.set(exchange.getRequestHeaders().getFirst(InternalServiceTokenFilter.HEADER));
            verification.set(InternalServiceTokens.verify(
                    header.get(), List.of(SECRET), "access-gateway", "POST /internal/echo", Instant.now()));
            byte[] body = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            InternalServiceAuth auth = auth(base);
            RestClient client =
                    InternalServiceClientBuilders.builderFor(auth).baseUrl(base).build();

            assertEquals(
                    "{\"ok\":true}",
                    client.post().uri("/internal/echo").retrieve().body(String.class));
            assertNotNull(header.get());
            assertTrue(verification.get().accepted(), "the token did not verify: " + verification.get());
            assertEquals("identity-access", verification.get().issuer());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void theRawDockerSseTransportSignsItsRequestToo() throws IOException {
        AtomicReference<InternalServiceTokens.Verification> verification = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/internal/docker-gateway/pull", exchange -> {
            String header = exchange.getRequestHeaders().getFirst(InternalServiceTokenFilter.HEADER);
            verification.set(InternalServiceTokens.verify(
                    header, List.of(SECRET), "access-gateway", "POST /internal/docker-gateway/pull", Instant.now()));
            byte[] body = "event: done\ndata: {}\n\n".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            RemoteDockerGateway gateway = new RemoteDockerGateway(RestClient.builder(), base, auth(base));
            AgentRecord agent = new AgentRecord(
                    new AgentId(UUID.randomUUID()),
                    new TenantId(UUID.randomUUID()),
                    "node-1",
                    "key",
                    "1.0.0",
                    Instant.parse("2026-01-01T00:00:00Z"),
                    Instant.parse("2026-01-01T00:01:00Z"),
                    null);

            gateway.pull(agent, "alpine:latest", null, null, progress -> {});

            assertNotNull(verification.get());
            assertTrue(verification.get().accepted(), "the SSE token did not verify: " + verification.get());
        } finally {
            server.stop(0);
        }
    }

    private static InternalServiceAuth auth(String targetBaseUrl) {
        return new InternalServiceAuth(
                SECRET,
                ISSUER,
                InternalServiceAudiences.of(Map.of("access-gateway", targetBaseUrl)),
                true,
                Duration.ofSeconds(2),
                Duration.ofSeconds(5));
    }
}
