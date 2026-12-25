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

import static com.lightningpom.core.port.DockerDaemon.LogChunk;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.dockerjava.core.DefaultDockerClientConfig;
import com.github.dockerjava.core.DockerClientConfig;
import com.lightningpom.core.port.DockerSwarmException;
import com.lightningpom.protocol.SwarmClusterActionArgs;
import com.lightningpom.protocol.SwarmLogTarget;
import com.lightningpom.protocol.SwarmServiceAction;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The cluster lifecycle against a socket this process owns: what reaches the engine, and what never does.
 *
 * <p>No Docker daemon is involved. The interesting assertions are the two echoes only this layer can turn
 * into engine calls - the swarm id for {@code LEAVE} and the node list for {@code REMOVE_NODE}/{@code
 * UPDATE_NODE} - and the fact that a refused echo produces no write at all.
 */
class LocalDockerDaemonClusterTest {

    private static final String SWARM = "{\"ID\":\"swarm-1\"}";
    private static final String NODES =
            "[{\"ID\":\"node-1\",\"Spec\":{\"Availability\":\"active\",\"Role\":\"worker\"},"
                    + "\"Version\":{\"Index\":4}}]";

    @Test
    void initAndJoinCarryTheAddressesAndTheTokenToTheEngine() throws Exception {
        try (Engine engine = new Engine()) {
            try (LocalDockerDaemon daemon = engine.daemon()) {
                daemon.changeCluster(
                        SwarmServiceAction.INIT, SwarmClusterActionArgs.init("10.0.0.1:2377", null, false, true));
                assertEquals(1, engine.writes.size());
                assertTrue(engine.writes.getFirst().path().endsWith("/swarm/init"));
                assertTrue(
                        engine.writes.getFirst().body().contains("10.0.0.1:2377"),
                        "the listen address reached the engine body: "
                                + engine.writes.getFirst().body());

                daemon.changeCluster(
                        SwarmServiceAction.JOIN,
                        SwarmClusterActionArgs.join(List.of("10.0.0.2:2377"), "SWMTKN-1-abc", null, null, true));
                assertEquals(2, engine.writes.size());
                assertTrue(engine.writes.get(1).path().endsWith("/swarm/join"));
                assertTrue(
                        engine.writes.get(1).body().contains("SWMTKN"),
                        "the token reached the engine body: "
                                + engine.writes.get(1).body());
                assertTrue(engine.writes.get(1).body().contains("10.0.0.2:2377"));
            }
        }
    }

    @Test
    void leaveChecksTheEchoAndSendsTheExplicitForce() throws Exception {
        try (Engine engine = new Engine()) {
            try (LocalDockerDaemon daemon = engine.daemon()) {
                DockerSwarmException wrong = assertThrows(
                        DockerSwarmException.class,
                        () -> daemon.changeCluster(
                                SwarmServiceAction.LEAVE, SwarmClusterActionArgs.leave("not-this-swarm", true)));
                assertEquals(DockerSwarmException.Reason.REJECTED, wrong.reason());
                assertEquals(0, engine.writes.size(), "a wrong swarm id never reached the engine");

                daemon.changeCluster(SwarmServiceAction.LEAVE, SwarmClusterActionArgs.leave("swarm-1", true));
                assertEquals(1, engine.writes.size());
                assertTrue(engine.writes.getFirst().path().endsWith("/swarm/leave"));
                assertTrue(engine.writes.getFirst().query().contains("force=true"));
            }
        }
    }

    @Test
    void aNodeThatIsNotInTheListIsRefusedAndARealOneIsUpdatedOrRemoved() throws Exception {
        try (Engine engine = new Engine()) {
            try (LocalDockerDaemon daemon = engine.daemon()) {
                assertThrows(
                        DockerSwarmException.class,
                        () -> daemon.changeCluster(
                                SwarmServiceAction.REMOVE_NODE,
                                SwarmClusterActionArgs.removeNode("node-404", "node-404")));
                assertEquals(0, engine.writes.size());

                daemon.changeCluster(
                        SwarmServiceAction.REMOVE_NODE, SwarmClusterActionArgs.removeNode("node-1", "node-1"));
                assertEquals(1, engine.writes.size());
                assertTrue(engine.writes.getFirst().path().contains("node-1"));

                daemon.changeCluster(
                        SwarmServiceAction.UPDATE_NODE, SwarmClusterActionArgs.updateNode("node-1", "DRAIN", null));
                assertEquals(2, engine.writes.size());
                assertTrue(engine.writes.get(1).path().contains("node-1"));
                assertTrue(
                        engine.writes.get(1).body().contains("drain")
                                || engine.writes.get(1).body().contains("DRAIN"),
                        "the availability reached the engine: "
                                + engine.writes.get(1).body());
            }
        }
    }

    /**
     * The manager's two log endpoints share the container stream's multiplexed format, and the target decides
     * which endpoint is called. The adapter owns nothing else here: the blocking/cancel machinery is the
     * container log path's, reused.
     */
    @Test
    void serviceAndTaskLogsStreamThroughTheManagersEndpoints() throws Exception {
        try (LogEndpoint endpoint = new LogEndpoint()) {
            List<LogChunk> chunks = new ArrayList<>();
            try (LocalDockerDaemon daemon = endpoint.daemon()) {
                daemon.logs(SwarmLogTarget.SERVICE, "svc-1", 5, false, chunks::add, () -> false);
            }
            assertEquals(1, chunks.size());
            assertEquals("service line\n", chunks.getFirst().text());
            assertTrue(endpoint.requested().contains("/services/svc-1/logs"), endpoint.requested());
            assertTrue(endpoint.requested().contains("tail=5"), endpoint.requested());

            chunks.clear();
            try (LocalDockerDaemon daemon = endpoint.daemon()) {
                daemon.logs(SwarmLogTarget.TASK, "task-1", 2, true, chunks::add, () -> false);
            }
            assertEquals("task line\n", chunks.getFirst().text());
            assertTrue(endpoint.requested().contains("/tasks/task-1/logs"), endpoint.requested());
            assertTrue(endpoint.requested().contains("follow=true"), endpoint.requested());
        }
    }

    /** A manager that streams one framed line for either target and remembers what was asked. */
    private static final class LogEndpoint implements AutoCloseable {

        private final HttpServer server;
        private final StringBuilder requested = new StringBuilder();

        LogEndpoint() throws IOException {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", exchange -> {
                String path = exchange.getRequestURI().getPath();
                String query = exchange.getRequestURI().getRawQuery();
                synchronized (requested) {
                    requested.append(path).append('?').append(query).append('\n');
                }
                exchange.getResponseHeaders().add("Content-Type", "application/vnd.docker.raw-stream");
                exchange.sendResponseHeaders(200, 0);
                String line = path.contains("/services/") ? "service line\n" : "task line\n";
                writeFrame(exchange, 1, line);
                exchange.getResponseBody().close();
            });
            server.start();
        }

        String requested() {
            synchronized (requested) {
                return requested.toString();
            }
        }

        LocalDockerDaemon daemon() {
            DockerClientConfig config = DefaultDockerClientConfig.createDefaultConfigBuilder()
                    .withDockerHost("tcp://127.0.0.1:" + server.getAddress().getPort())
                    .build();
            return new LocalDockerDaemon(config);
        }

        private static void writeFrame(HttpExchange exchange, int stream, String text) throws IOException {
            byte[] payload = text.getBytes(UTF_8);
            byte[] header = new byte[8];
            header[0] = (byte) stream;
            header[4] = (byte) (payload.length >> 24);
            header[5] = (byte) (payload.length >> 16);
            header[6] = (byte) (payload.length >> 8);
            header[7] = (byte) payload.length;
            exchange.getResponseBody().write(header);
            exchange.getResponseBody().write(payload);
            exchange.getResponseBody().flush();
        }

        @Override
        public void close() {
            server.stop(0);
        }
    }

    private record Write(String method, String path, String query, String body) {}

    /** An engine that answers the two reads these checks need and records every write. */
    private static final class Engine implements AutoCloseable {

        private final HttpServer server;
        private final List<Write> writes = new ArrayList<>();

        Engine() throws IOException {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", exchange -> {
                String method = exchange.getRequestMethod();
                String path = exchange.getRequestURI().getPath();
                String query = exchange.getRequestURI().getRawQuery();
                byte[] body = exchange.getRequestBody().readAllBytes();
                if ("GET".equals(method)) {
                    String answer = path.endsWith("/swarm") ? SWARM : path.endsWith("/nodes") ? NODES : "{}";
                    exchange.getResponseHeaders().add("Content-Type", "application/json");
                    exchange.sendResponseHeaders(200, answer.getBytes(UTF_8).length);
                    try (var out = exchange.getResponseBody()) {
                        out.write(answer.getBytes(UTF_8));
                    }
                    return;
                }
                writes.add(new Write(method, path, query == null ? "" : query, new String(body, UTF_8)));
                exchange.sendResponseHeaders(200, -1);
            });
            server.start();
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
