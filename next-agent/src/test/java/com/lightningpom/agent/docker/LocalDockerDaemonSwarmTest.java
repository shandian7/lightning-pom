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
import com.lightningpom.protocol.SwarmNodesResult;
import com.lightningpom.protocol.SwarmServiceAction;
import com.lightningpom.protocol.SwarmServicesResult;
import com.lightningpom.protocol.SwarmTasksResult;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * The agent's Swarm mapping against a socket this process owns.
 *
 * <p>No Docker daemon is needed and none is used: the engine API is HTTP, so a JDK {@link HttpServer} can
 * answer {@code /nodes}, {@code /services} and {@code /tasks} with the same bytes a real manager would. That
 * makes the mapping and the failure translation testable on a CI machine that has never installed Docker.
 *
 * <p>The fixture speaks the engine's own spelling - lower case states and roles, the way a real manager
 * answers - because a mapping that only works on a fixture the test wrote is not a mapping.
 */
class LocalDockerDaemonSwarmTest {

    private static final String NODES = "[{\"ID\":\"node-1\",\"Spec\":{\"Name\":\"edge-1\",\"Role\":\"manager\","
            + "\"Availability\":\"active\"},\"Status\":{\"State\":\"ready\",\"Addr\":\"10.0.0.1:2377\"}}]";

    private static final String SERVICES = "[{\"ID\":\"svc-1\",\"Version\":{\"Index\":7},\"Spec\":{\"Name\":\"web\","
            + "\"TaskTemplate\":{\"ContainerSpec\":{\"Image\":\"nginx:1.27\",\"Env\":[\"TZ=UTC\"]}},"
            + "\"Mode\":{\"Replicated\":{\"Replicas\":3}}}}]";

    private static final String TASKS = "[{\"ID\":\"task-1\",\"Name\":\"web.1\",\"ServiceID\":\"svc-1\","
            + "\"NodeID\":\"node-1\",\"DesiredState\":\"running\",\"Status\":{\"State\":\"running\"}}]";

    @Test
    void theClusterIsMappedWithoutInventingAnything() throws Exception {
        try (Engine engine = Engine.answering(Map.of("/nodes", NODES, "/services", SERVICES, "/tasks", TASKS))) {
            try (LocalDockerDaemon daemon = engine.daemon()) {
                SwarmNodesResult.Node node = daemon.swarmNodes().getFirst();
                assertEquals("node-1", node.id(), "the id is the engine's, not a guess");
                assertEquals("edge-1", node.name(), "the name is the one the cluster knows the node by");
                assertEquals("10.0.0.1:2377", node.address());
                assertEquals("READY", node.state(), "the node's own state, read from the engine");
                assertEquals("MANAGER", node.role());
                assertEquals("ACTIVE", node.availability());

                SwarmServicesResult.Service service = daemon.swarmServices().getFirst();
                assertEquals("svc-1", service.id());
                assertEquals("web", service.name());
                assertEquals("nginx:1.27", service.image(), "the image is the task template's own");
                assertEquals("REPLICATED", service.mode());
                assertEquals(3, service.replicas());
                assertEquals(7L, service.version(), "the engine version the console edits at");
                assertEquals("web", service.spec().name(), "the full spec rides with the row, not on a second read");
                assertEquals(3, service.spec().replicas());
                assertEquals("TZ=UTC", service.spec().env().getFirst());

                SwarmTasksResult.Task task = daemon.swarmTasks().getFirst();
                assertEquals("task-1", task.id());
                assertEquals("web.1", task.name());
                assertEquals("svc-1", task.serviceId());
                assertEquals("node-1", task.nodeId());
                assertEquals("RUNNING", task.desiredState());
                assertEquals("RUNNING", task.state());
            }
        }
    }

    /**
     * A machine that is not a manager is the case the whole design turns on: the engine refuses, and the
     * refusal has to arrive as "this machine cannot answer" rather than as a generic failure - the operator's
     * next step is to pick the manager, not to retry here.
     */
    @Test
    void aMachineThatIsNotAManagerCannotAnswer() throws Exception {
        try (Engine engine = Engine.refusing("/nodes", 503)) {
            try (LocalDockerDaemon daemon = engine.daemon()) {
                DockerSwarmException failure = assertThrows(DockerSwarmException.class, () -> daemon.swarmNodes());
                assertEquals(DockerSwarmException.Reason.UNAVAILABLE, failure.reason());
                assertTrue(
                        failure.getMessage().contains("swarm nodes"),
                        "the sentence must name what was asked, not the host: " + failure.getMessage());
            }
        }
    }

    /**
     * An engine that understood the question and refused it is a different fact with a different next step,
     * so it does not arrive as "this machine cannot answer".
     */
    @Test
    void anEngineThatRefusesTheQuestionIsNotTheSameAsAMachineThatCannotAnswer() throws Exception {
        try (Engine engine = Engine.refusing("/services", 400)) {
            try (LocalDockerDaemon daemon = engine.daemon()) {
                DockerSwarmException failure = assertThrows(DockerSwarmException.class, () -> daemon.swarmServices());
                assertEquals(DockerSwarmException.Reason.REJECTED, failure.reason());
            }
        }
    }

    /**
     * The two guards a service change depends on live next to the engine: a removal only runs when the echoed
     * name matches what the engine reports, and an image update only runs at the version it was read at. A
     * caller that guessed either is refused before DELETE or POST reaches the engine.
     */
    @Test
    void aRemovalChecksTheEchoAndAnUpdateChecksTheVersionBeforeCallingTheEngine() throws Exception {
        String service = "{\"ID\":\"svc-1\",\"Spec\":{\"Name\":\"web\",\"TaskTemplate\":"
                + "{\"ContainerSpec\":{\"Image\":\"nginx:1.27\"}},\"Mode\":{\"Replicated\":{\"Replicas\":3}}},"
                + "\"Version\":{\"Index\":7}}";
        try (RecordingEngine engine = RecordingEngine.serving(service)) {
            try (LocalDockerDaemon daemon = engine.daemon()) {
                DockerSwarmException wrongEcho = assertThrows(
                        DockerSwarmException.class,
                        () -> daemon.changeService(SwarmServiceAction.REMOVE, "svc-1", "not-web", null, 0));
                assertEquals(DockerSwarmException.Reason.REJECTED, wrongEcho.reason());
                assertEquals(0, engine.deletes(), "a wrong name never reached the engine");

                DockerSwarmException staleVersion = assertThrows(
                        DockerSwarmException.class,
                        () -> daemon.changeService(SwarmServiceAction.IMAGE_UPDATE, "svc-1", null, "nginx:1.28", 6));
                assertEquals(DockerSwarmException.Reason.REJECTED, staleVersion.reason());
                assertEquals(0, engine.updates(), "a stale version never reached the engine");

                daemon.changeService(SwarmServiceAction.REMOVE, "svc-1", "web", null, 0);
                assertEquals(1, engine.deletes(), "the right name removed the service");

                daemon.changeService(SwarmServiceAction.IMAGE_UPDATE, "svc-1", null, "nginx:1.28", 7);
                assertEquals(1, engine.updates(), "the current version replaced the image");
                assertTrue(engine.lastUpdate().contains("nginx:1.28"), "the new image reached the engine");
            }
        }
    }

    /**
     * An engine that answers every GET with one service and records the writes. The inspect/update/remove
     * paths are the engine's own and need not be spelled here: what the test owns is that no write reached
     * the engine on a failed guard, and exactly one did when the guard passed.
     */
    private static final class RecordingEngine implements AutoCloseable {
        /** Mutable counters shared with the HTTP handler, which runs on the server's own thread. */
        private static final class Counts {
            volatile int deletes;
            volatile int updates;
            volatile String lastUpdate = "";
        }

        private final HttpServer server;
        private final Counts counts;

        int deletes() {
            return counts.deletes;
        }

        int updates() {
            return counts.updates;
        }

        String lastUpdate() {
            return counts.lastUpdate;
        }

        private RecordingEngine(HttpServer server, Counts counts) {
            this.server = server;
            this.counts = counts;
        }

        static RecordingEngine serving(String serviceJson) throws IOException {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            byte[] body = serviceJson.getBytes(UTF_8);
            Counts counts = new Counts();
            server.createContext("/", exchange -> {
                String method = exchange.getRequestMethod();
                if ("GET".equals(method)) {
                    exchange.getResponseHeaders().add("Content-Type", "application/json");
                    exchange.sendResponseHeaders(200, body.length);
                    try (var out = exchange.getResponseBody()) {
                        out.write(body);
                    }
                    return;
                }
                if ("DELETE".equals(method)) {
                    counts.deletes++;
                } else {
                    counts.updates++;
                    counts.lastUpdate = new String(exchange.getRequestBody().readAllBytes(), UTF_8);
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

    /** An HTTP endpoint that answers one fixed JSON document per path, or one refusal for all of them. */
    private static final class Engine implements AutoCloseable {

        private final HttpServer server;

        private Engine(HttpServer server) {
            this.server = server;
        }

        static Engine answering(Map<String, String> paths) throws IOException {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            paths.forEach((path, json) -> {
                byte[] body = json.getBytes(UTF_8);
                server.createContext(path, exchange -> {
                    exchange.getResponseHeaders().add("Content-Type", "application/json");
                    exchange.sendResponseHeaders(200, body.length);
                    try (var out = exchange.getResponseBody()) {
                        out.write(body);
                    }
                });
            });
            server.start();
            return new Engine(server);
        }

        static Engine refusing(String path, int status) throws IOException {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            byte[] body = "{\"message\":\"this node is not a swarm manager\"}".getBytes(UTF_8);
            server.createContext(path, exchange -> {
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(status, body.length);
                try (var out = exchange.getResponseBody()) {
                    out.write(body);
                }
            });
            server.start();
            return new Engine(server);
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
