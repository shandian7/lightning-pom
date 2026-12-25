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
package com.lightningpom.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.lightningpom.credential.AgentKeyStore;
import com.lightningpom.session.SessionPaths;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The runner enrolls through the same code machinery at its own door: the request goes to
 * {@code /api/v1/runner/enrollment} and carries {@code runnerVersion} — the field the runner controller
 * reads. Everything else (classify, retry, the marker in the data directory) is the agent's own machinery
 * under its parameterized core.
 */
class AgentEnrollmentRunnerPathTest {

    @Test
    void theRunnerEnrollmentHitsItsOwnDoorWithItsOwnVersionField(@TempDir Path dir) throws IOException {
        AtomicReference<String> path = new AtomicReference<>();
        AtomicReference<String> body = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext(SessionPaths.RUNNER_ENROLLMENT, exchange -> {
            path.set(exchange.getRequestURI().getPath());
            body.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] payload = "{\"runnerId\":\"r-1\"}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(201, payload.length);
            exchange.getResponseBody().write(payload);
            exchange.close();
        });
        server.start();
        try {
            URI ws = URI.create("ws://127.0.0.1:" + server.getAddress().getPort());
            AgentKeyStore keys = new AgentKeyStore(dir);
            AgentKeyStore.AgentIdentity identity = keys.loadOrGenerate();

            AgentEnrollment.Outcome outcome =
                    AgentEnrollment.ensureRunnerEnrolled(ws, dir, "one-time-code", identity, "1.0.0", "build-01");

            assertEquals(AgentEnrollment.Outcome.READY, outcome);
            assertEquals(SessionPaths.RUNNER_ENROLLMENT, path.get());
            String sent = body.get();
            assertEquals(true, sent.contains("\"code\":\"one-time-code\""), sent);
            assertEquals(true, sent.contains("\"runnerVersion\":\"1.0.0\""), sent);
            assertEquals(
                    true,
                    sent.contains("\"publicKey\":\"" + identity.publicKey().toHex() + "\""),
                    sent);
            // The success marker is the agent machinery's: a second call does not re-present the code.
            assertEquals(
                    AgentEnrollment.Outcome.READY,
                    AgentEnrollment.ensureRunnerEnrolled(ws, dir, "one-time-code", identity, "1.0.0", "build-01"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void theAgentDoorKeepsItsOwnShapeAfterTheGeneralization() {
        assertEquals(
                URI.create("http://127.0.0.1:8080/api/v1/agent/enrollment"),
                AgentEnrollment.enrollmentUri(URI.create("ws://127.0.0.1:8080/api/v1/agent/session")));
        assertEquals(
                URI.create("http://127.0.0.1:8080/api/v1/runner/enrollment"),
                AgentEnrollment.enrollmentUri(
                        URI.create("ws://127.0.0.1:8080/api/v1/agent/session"), SessionPaths.RUNNER_ENROLLMENT));
    }
}
