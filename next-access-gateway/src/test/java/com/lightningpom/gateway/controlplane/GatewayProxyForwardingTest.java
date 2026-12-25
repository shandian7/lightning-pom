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
package com.lightningpom.gateway.controlplane;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import com.lightningpom.core.security.Role;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * The forwarder itself, against a stub service rather than a second Spring context.
 *
 * <p>What this holds: a path the route table names leaves this process and comes back unchanged - method, query,
 * cookie, CSRF header, status, response headers and body - while a path the table does not name is still answered
 * here as {@code UNKNOWN_PATH}. Those are the two decisions the edge makes about every API call, and both are
 * invisible unless something outside this process answers one of them.
 */
@AutoConfigureMockMvc
@Tag("standalone-delivery")
@SpringBootTest
@Import(GatewayBoundaryAuth.TestAuth.class)
class GatewayProxyForwardingTest {

    private static final List<String> SEEN = new CopyOnWriteArrayList<>();
    private static HttpServer downstream;

    @BeforeAll
    static void startDownstream() throws IOException {
        downstream = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        downstream.createContext("/", exchange -> {
            String body = "{\"hello\":\"world\"}";
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.getResponseHeaders().add("X-From-Downstream", "yes");
            exchange.sendResponseHeaders(200, body.getBytes(StandardCharsets.UTF_8).length);
            try (var out = exchange.getResponseBody()) {
                out.write(body.getBytes(StandardCharsets.UTF_8));
            }
            SEEN.add(exchange.getRequestMethod()
                    + " "
                    + exchange.getRequestURI()
                    + " cookie=" + exchange.getRequestHeaders().getFirst("Cookie")
                    + " csrf=" + exchange.getRequestHeaders().getFirst("X-CSRF-TOKEN"));
        });
        downstream.start();
    }

    @AfterAll
    static void stopDownstream() {
        downstream.stop(0);
    }

    @DynamicPropertySource
    static void routeToTheStub(DynamicPropertyRegistry registry) {
        registry.add("lightningpom.gateway.routes[0].pattern", () -> "/api/v1/session");
        registry.add("lightningpom.gateway.routes[0].service", () -> "identity-access");
        registry.add(
                "lightningpom.remote.identity-access.url",
                () -> "http://127.0.0.1:" + downstream.getAddress().getPort());
    }

    @Autowired
    private MockMvc mvc;

    @Test
    void aRoutedCallIsForwardedAndTheAnswerComesBackUnchanged() throws Exception {
        MvcResult answer = mvc.perform(get("/api/v1/session")
                        .session(GatewayBoundaryAuth.session(Role.OWNER))
                        .cookie(new jakarta.servlet.http.Cookie("JSESSIONID", "forwarded-session"))
                        .header("X-CSRF-TOKEN", "forwarded-token"))
                .andReturn();

        assertEquals(200, answer.getResponse().getStatus());
        assertEquals("{\"hello\":\"world\"}", answer.getResponse().getContentAsString());
        assertEquals("yes", answer.getResponse().getHeader("X-From-Downstream"));
        assertEquals(1, SEEN.size(), "the stub was not reached exactly once");
        assertTrue(
                SEEN.getFirst().startsWith("GET /api/v1/session"),
                "the method and path were not passed through: " + SEEN.getFirst());
        assertTrue(
                SEEN.getFirst().contains("cookie=JSESSIONID=forwarded-session"),
                "the session cookie did not travel: " + SEEN.getFirst());
        assertTrue(
                SEEN.getFirst().contains("csrf=forwarded-token"), "the CSRF header did not travel: " + SEEN.getFirst());
    }

    /** A path with no route is this process's answer, never a forward into somebody else's 404. */
    @Test
    void aPathWithNoRouteIsAnsweredHereAsUnknown() throws Exception {
        String body = mvc.perform(get("/api/v1/no-such-route").session(GatewayBoundaryAuth.session(Role.OWNER)))
                .andReturn()
                .getResponse()
                .getContentAsString();

        assertTrue(body.contains("UNKNOWN_PATH"), "the edge did not answer for the unknown path: " + body);
        assertTrue(SEEN.isEmpty(), "an unrouted call was forwarded anyway: " + SEEN);
    }
}
