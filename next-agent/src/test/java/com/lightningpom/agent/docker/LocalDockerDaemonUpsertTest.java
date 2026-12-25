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
package com.lightningpom.agent.docker;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.dockerjava.core.DefaultDockerClientConfig;
import com.github.dockerjava.core.DockerClientConfig;
import com.lightningpom.core.port.DockerSwarmException;
import com.lightningpom.protocol.SwarmServiceSpec;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The full service spec as the engine receives it, against a socket this process owns.
 *
 * <p>The mapping is the product here: a field group that the agent forgot to carry - a volume, a port, a
 * resource ceiling - would leave an operator believing the service was created as specified when it was not.
 * The fake engine records the JSON body of each write, so the test asserts the engine's own spelling rather
 * than the Java object the agent built.
 */
class LocalDockerDaemonUpsertTest {

    @Test
    void aCreateCarriesEveryFieldGroupToTheEngine() throws Exception {
        try (RecordingEngine engine = RecordingEngine.start()) {
            try (LocalDockerDaemon daemon = engine.daemon()) {
                String id = daemon.upsertService(fullSpec(), null, 0);
                assertEquals("svc-new", id, "the id is the engine's, from the create response");
                assertEquals(1, engine.creates());
                String body = engine.lastCreate();
                assertTrue(body.contains("\"Name\":\"web\""), body);
                assertTrue(body.contains("\"Image\":\"nginx:1.27\""), body);
                assertTrue(body.contains("\"Replicas\":3"), body);
                assertTrue(body.contains("\"Hostname\":\"web-1\""), body);
                assertTrue(body.contains("\"Args\":[\"--v=1\"]"), body);
                assertTrue(body.contains("\"Env\":[\"TZ=UTC\"]"), body);
                assertTrue(body.contains("\"Command\":[\"/bin/sh\"]"), body);
                assertTrue(body.contains("\"/srv/web\""), "the volume source reached the engine");
                assertTrue(body.contains("\"NanoCPUs\""), "the resource ceiling reached the engine");
                assertTrue(body.contains("\"PublishedPort\":8080"), "the port reached the engine");
                assertTrue(body.contains("\"FailureAction\":\"rollback\""), "the update policy reached the engine");
            }
        }
    }

    @Test
    void anUpdateCarriesTheVersionTheSpecWasReadAt() throws Exception {
        try (RecordingEngine engine = RecordingEngine.start()) {
            try (LocalDockerDaemon daemon = engine.daemon()) {
                String id = daemon.upsertService(fullSpec(), "svc-1", 7L);
                assertEquals("svc-1", id);
                assertEquals(1, engine.updates());
                assertEquals(0, engine.creates(), "an update never creates");
                assertTrue(engine.lastUpdatePath().contains("svc-1"), "the engine was asked about the named service");
                assertTrue(
                        engine.lastUpdatePath().contains("version=7"),
                        "the optimistic version is the engine's to check, so it has to be sent: "
                                + engine.lastUpdatePath());
            }
        }
    }

    @Test
    void anEngineRefusalArrivesAsRejectedNotAsAMachineThatCannotAnswer() throws Exception {
        try (RecordingEngine engine = RecordingEngine.refusingCreate()) {
            try (LocalDockerDaemon daemon = engine.daemon()) {
                DockerSwarmException failure =
                        assertThrows(DockerSwarmException.class, () -> daemon.upsertService(fullSpec(), null, 0));
                assertEquals(DockerSwarmException.Reason.REJECTED, failure.reason());
            }
        }
    }

    private static SwarmServiceSpec fullSpec() {
        return new SwarmServiceSpec(
                "web",
                SwarmServiceSpec.SwarmServiceMode.REPLICATED,
                3,
                "nginx:1.27",
                "web-1",
                List.of("--v=1"),
                List.of("/bin/sh"),
                List.of("TZ=UTC"),
                List.of(new SwarmServiceSpec.Volume(
                        "/srv/web", "/data", SwarmServiceSpec.Volume.MountType.BIND, false)),
                new SwarmServiceSpec.Resources(
                        new SwarmServiceSpec.ResourceSpec(500_000_000L, 256L * 1024 * 1024), null),
                new SwarmServiceSpec.Endpoint(
                        SwarmServiceSpec.Endpoint.ResolutionMode.VIP,
                        List.of(new SwarmServiceSpec.Port(
                                80,
                                8080,
                                SwarmServiceSpec.Port.Protocol.TCP,
                                SwarmServiceSpec.Port.PublishMode.INGRESS))),
                new SwarmServiceSpec.UpdatePolicy(
                        SwarmServiceSpec.UpdatePolicy.FailureAction.ROLLBACK,
                        SwarmServiceSpec.UpdatePolicy.UpdateOrder.STOP_FIRST,
                        2L,
                        null,
                        null,
                        null),
                null);
    }

    /** An engine that records writes and returns an id on create. */
    private static final class RecordingEngine implements AutoCloseable {
        private static final class Counts {
            volatile int creates;
            volatile int updates;
            volatile String lastCreate = "";
            volatile String lastUpdatePath = "";
            volatile boolean refuse;
        }

        private final HttpServer server;
        private final Counts counts;

        private RecordingEngine(HttpServer server, Counts counts) {
            this.server = server;
            this.counts = counts;
        }

        int creates() {
            return counts.creates;
        }

        int updates() {
            return counts.updates;
        }

        String lastCreate() {
            return counts.lastCreate;
        }

        String lastUpdatePath() {
            return counts.lastUpdatePath;
        }

        static RecordingEngine start() throws IOException {
            return create(false);
        }

        static RecordingEngine refusingCreate() throws IOException {
            return create(true);
        }

        private static RecordingEngine create(boolean refuse) throws IOException {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            Counts counts = new Counts();
            counts.refuse = refuse;
            server.createContext("/", exchange -> {
                String method = exchange.getRequestMethod();
                String path = exchange.getRequestURI().getPath();
                if ("POST".equals(method)) {
                    byte[] body = exchange.getRequestBody().readAllBytes();
                    if (path.endsWith("/update")) {
                        counts.updates++;
                        counts.lastUpdatePath = exchange.getRequestURI().toString();
                        exchange.sendResponseHeaders(200, -1);
                    } else {
                        counts.creates++;
                        counts.lastCreate = new String(body, UTF_8);
                        if (counts.refuse) {
                            byte[] err = "{\"message\":\"name conflict\"}".getBytes(UTF_8);
                            exchange.getResponseHeaders().add("Content-Type", "application/json");
                            exchange.sendResponseHeaders(409, err.length);
                            try (var out = exchange.getResponseBody()) {
                                out.write(err);
                            }
                            return;
                        }
                        byte[] response = "{\"ID\":\"svc-new\"}".getBytes(UTF_8);
                        exchange.getResponseHeaders().add("Content-Type", "application/json");
                        exchange.sendResponseHeaders(200, response.length);
                        try (var out = exchange.getResponseBody()) {
                            out.write(response);
                        }
                    }
                    return;
                }
                exchange.sendResponseHeaders(200, -1);
            });
            server.start();
            return new RecordingEngine(server, counts);
        }

        LocalDockerDaemon daemon() {
            DockerClientConfig config = DefaultDockerClientConfig.createDefaultConfigBuilder()
                    .withDockerHost("tcp://127.0.0.1:" + server.getAddress().getPort())
                    .build();
            return new LocalDockerDaemon(config);
        }

        @Override
        public void close() {
            server.stop(0);
        }
    }
}
