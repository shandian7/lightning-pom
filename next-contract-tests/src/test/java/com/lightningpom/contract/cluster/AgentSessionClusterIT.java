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
package com.lightningpom.contract.cluster;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jayway.jsonpath.JsonPath;
import com.lightningpom.agent.AgentDaemon;
import com.lightningpom.agent.AgentSettings;
import com.lightningpom.agent.exec.ExecRoots;
import com.lightningpom.agent.exec.ExecutionEnvironment;
import com.lightningpom.agent.exec.ExecutionPolicy;
import com.lightningpom.agent.file.FileRoots;
import com.lightningpom.agent.session.AgentSessionClient;
import com.lightningpom.agent.session.ReconnectPolicy;
import com.lightningpom.asset.AssetOperationsApplication;
import com.lightningpom.audit.AuditServiceApplication;
import com.lightningpom.contract.ConsoleClient;
import com.lightningpom.contract.MarkerSleepingCommand;
import com.lightningpom.controlplane.session.LyingHeartbeat;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.port.CommandAbortStore;
import com.lightningpom.core.port.RunningCommandStore;
import com.lightningpom.credential.Ed25519;
import com.lightningpom.gateway.AccessGatewayApplication;
import com.lightningpom.gateway.controlplane.session.AgentSessionHandler;
import com.lightningpom.identity.IdentityAccessApplication;
import com.lightningpom.pipeline.PipelineBuildApplication;
import com.lightningpom.platform.infra.jdbc.abort.JdbcCommandAbortStore;
import com.lightningpom.platform.infra.jdbc.abort.JdbcRunningCommandStore;
import com.lightningpom.protocol.HelloAck;
import com.lightningpom.protocol.OpaqueBytes;
import com.lightningpom.session.SessionPaths;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * The end-to-end chain on the real multi-service cluster: a machine enrolls through the edge, connects outbound over
 * its own key to the gateway that holds the session, runs one real process dispatched through the operator's
 * HTTP route - answered by asset-operations and sent to the gateway over its internal command door - and both
 * events land on the audit trail that the audit service reads back and verifies.
 *
 * <p>This is the suite that replaces the single-context end-to-end slice. Here the operator's request changes
 * processes twice: the gateway routes {@code POST /api/v1/agents/{id}/commands} to asset-operations, which asks
 * the gateway to send the frame on the live socket. The audit rows come from two services' own chains
 * (pipeline-build for enrollment, asset-operations for dispatch), and the audit service reads both from the
 * shared schema. No single JVM observes all of it.
 */
@Tag("standalone-delivery")
class AgentSessionClusterIT {

    private static final String LOGIN = "cluster-owner";
    private static final String PASSWORD = "cluster-secret-1";
    private static final String JAVA_BINARY =
            ProcessHandle.current().info().command().orElse("java");
    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void anEnrolledAgentRunsACommandThroughTheEdgeAndTheAuditServiceVerifiesItsChains(@TempDir Path agentHome)
            throws Exception {
        ConsoleClient console = signIn();
        String name = "web-e2e-" + UUID.randomUUID().toString().substring(0, 8);
        String secret = mintCode(console, name);
        Path execRoot = Files.createDirectories(agentHome.resolve("work"));

        Thread daemon = Thread.ofPlatform()
                .name("contract-e2e-daemon")
                .daemon()
                .start(() -> new AgentDaemon(settings(name, agentHome, secret, execRoot)).run());
        try {
            AgentRow agent = awaitAgent(name);
            // The standalone gateway keeps its session registry in memory, so "connected" is observed on the
            // agent row it updates at activation: the HELLO capability advertisement lands with the handshake.
            await().atMost(Duration.ofSeconds(30))
                    .alias("the machine's session is accepted at the gateway")
                    .until(() -> runningCommandsAdvertised(agent.id()));

            String body = JSON.writeValueAsString(Map.of(
                    "argv",
                    List.of(JAVA_BINARY, "-version"),
                    "timeoutMillis",
                    20_000L,
                    "environment",
                    Map.of(),
                    "rootId",
                    "work",
                    "relativePath",
                    "."));
            HttpResponse<String> started = console.post("/api/v1/agents/" + agent.id() + "/commands", body);
            assertEquals(202, started.statusCode(), started.body());
            String runId = ConsoleClient.field(started.body(), "runId");

            Map<String, Object> outcome = awaitRun(console, agent.id(), runId);
            assertEquals("SUCCEEDED", outcome.get("status"), "the command did not succeed: " + outcome);
            assertEquals(0, ((Number) outcome.get("exitCode")).intValue());
            int outputBytes =
                    ((Number) outcome.get("stdoutBytes")).intValue() + ((Number) outcome.get("stderrBytes")).intValue();
            assertTrue(outputBytes > 0, "java -version produced no output: " + outcome);

            // The trail is assembled by audit-service from every service's own chain in the shared schema.
            HttpResponse<String> trail = console.get("/api/v1/audit/trail?limit=100");
            assertEquals(200, trail.statusCode(), trail.body());
            List<Map<String, Object>> mine = trailEntriesAbout(trail.body(), agent.id());
            Map<String, Object> registered = entryWithAction(mine, "agent.register");
            Map<String, Object> dispatched = entryWithAction(mine, "command.dispatch");

            assertEquals(
                    "lightningpom-pipeline-build",
                    registered.get("service"),
                    "the enrollment row belongs to pipeline-build's own chain");
            assertEquals(
                    "lightningpom-asset-operations",
                    dispatched.get("service"),
                    "the dispatch row belongs to asset-operations' own chain");
            assertTrue(
                    String.valueOf(dispatched.get("detail")).contains("exit=0"),
                    "the dispatch row does not carry the outcome: " + dispatched.get("detail"));
            assertTrue(
                    ((Number) registered.get("occurredAtEpochMillis")).longValue()
                            <= ((Number) dispatched.get("occurredAtEpochMillis")).longValue(),
                    "enrollment must be recorded before the command it admitted");

            HttpResponse<String> health = console.get("/api/v1/audit/health");
            assertEquals(200, health.statusCode(), health.body());
            assertEquals(
                    Boolean.TRUE,
                    JsonPath.read(health.body(), "$.intact"),
                    "the audit chains across services did not verify: " + health.body());
            assertEquals(
                    Boolean.TRUE,
                    JsonPath.read(health.body(), "$.complete"),
                    "the audit chain walk claims it stopped early: " + health.body());
            assertTrue(
                    ((Number) JsonPath.read(health.body(), "$.events")).longValue() >= 2,
                    "the audit service read fewer events than this test wrote: " + health.body());
        } finally {
            daemon.interrupt();
            daemon.join(Duration.ofSeconds(10));
        }
    }

    @Test
    void abortThroughTheOperatorRouteStopsTheChildAndBothRecordsReachTheTrail(@TempDir Path agentHome)
            throws Exception {
        ConsoleClient console = signIn();
        String name = "web-abort-" + UUID.randomUUID().toString().substring(0, 8);
        String secret = mintCode(console, name);
        Path execRoot = Files.createDirectories(agentHome.resolve("work"));
        Path marker = execRoot.resolve("started.txt");

        Thread daemon = Thread.ofPlatform()
                .name("contract-abort-daemon")
                .daemon()
                .start(() -> new AgentDaemon(settings(name, agentHome, secret, execRoot)).run());
        try {
            AgentRow agent = awaitAgent(name);
            await().atMost(Duration.ofSeconds(30))
                    .alias("the machine's session is accepted at the gateway")
                    .until(() -> runningCommandsAdvertised(agent.id()));

            String body = JSON.writeValueAsString(Map.of(
                    "argv",
                    List.of(
                            JAVA_BINARY,
                            "-cp",
                            System.getProperty("java.class.path"),
                            MarkerSleepingCommand.class.getName(),
                            marker.toString(),
                            "30"),
                    "timeoutMillis",
                    120_000L,
                    "environment",
                    Map.of(),
                    "rootId",
                    "work",
                    "relativePath",
                    "."));
            HttpResponse<String> started = console.post("/api/v1/agents/" + agent.id() + "/commands", body);
            assertEquals(202, started.statusCode(), started.body());
            String runId = ConsoleClient.field(started.body(), "runId");

            await().atMost(Duration.ofSeconds(30))
                    .alias("the child process writes its start marker")
                    .until(() -> Files.exists(marker));
            HttpResponse<String> running = console.get("/api/v1/agents/" + agent.id() + "/commands/runs/" + runId);
            assertEquals(200, running.statusCode(), running.body());
            String commandId = JsonPath.read(running.body(), "$.commandId");

            HttpResponse<String> aborted = console.post(
                    "/api/v1/agents/" + agent.id() + "/commands/" + commandId + "/abort?reason=operator%20asked", null);
            assertEquals(202, aborted.statusCode(), aborted.body());
            assertEquals(
                    "aborting",
                    JsonPath.read(aborted.body(), "$.outcome"),
                    "the gateway holds the socket and is driving this command, so it was told directly");

            Map<String, Object> outcome = awaitRun(console, agent.id(), runId);
            assertEquals("ABORTED", outcome.get("status"), "the aborted run ended as something else: " + outcome);
            assertNull(outcome.get("exitCode"), "a killed process must not report an exit code: " + outcome);

            HttpResponse<String> trail = console.get("/api/v1/audit/trail?limit=100");
            assertEquals(200, trail.statusCode(), trail.body());
            List<Map<String, Object>> mine = trailEntriesAbout(trail.body(), agent.id());
            Map<String, Object> dispatched = entryWithAction(mine, "command.dispatch");
            Map<String, Object> abortRecord = entryWithAction(mine, "command.abort");
            assertTrue(
                    String.valueOf(dispatched.get("detail")).contains("commandId=" + commandId),
                    "the dispatch row does not name the command that ran: " + dispatched.get("detail"));
            String abortDetail = String.valueOf(abortRecord.get("detail"));
            assertTrue(
                    abortDetail.contains("commandId=" + commandId),
                    "the abort row does not name the command it stopped: " + abortDetail);
            assertTrue(
                    abortDetail.contains("outcome=SENT"),
                    "the abort row does not say the instruction was delivered: " + abortDetail);
        } finally {
            daemon.interrupt();
            daemon.join(Duration.ofSeconds(10));
        }
    }

    private static String mintCode(ConsoleClient client, String agentName) throws Exception {
        HttpResponse<String> response =
                client.post("/api/v1/enrollment-codes", "{\"agentName\":\"" + agentName + "\",\"ttlSeconds\":600}");
        assertEquals(201, response.statusCode(), response.body());
        return ConsoleClient.field(response.body(), "code");
    }

    private static AgentSettings settings(String name, Path agentHome, String secret, Path execRoot) {
        return new AgentSettings(
                URI.create("ws://127.0.0.1:" + ClusterHolder.gatewayPort + SessionPaths.AGENT_SESSION),
                name,
                agentHome,
                Duration.ofSeconds(20),
                false,
                "",
                FileRoots.DEFAULT_MAX_FILE_BYTES,
                AgentSettings.DEFAULT_SERVICE_LOG_QUOTA_BYTES,
                secret,
                null,
                null,
                null,
                "work=" + execRoot,
                AgentSettings.EXEC_POLICY_ENFORCE,
                null,
                false);
    }

    private static ConsoleClient signIn() throws Exception {
        ConsoleClient client = new ConsoleClient(ClusterHolder.edge);
        assertEquals(200, client.signIn(LOGIN, PASSWORD).statusCode());
        return client;
    }

    private static AgentRow awaitAgent(String name) throws Exception {
        await().atMost(Duration.ofSeconds(30))
                .alias("the machine becomes an agent")
                .until(() -> {
                    try {
                        return agents(name).length == 1;
                    } catch (Exception unusable) {
                        return false;
                    }
                });
        return agents(name)[0];
    }

    private static AgentRow[] agents(String name) throws Exception {
        Path database = ClusterHolder.cluster.database();
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + database);
                PreparedStatement query =
                        connection.prepareStatement("SELECT id, name, tenant_id FROM agent WHERE name = ?")) {
            query.setString(1, name);
            try (ResultSet rows = query.executeQuery()) {
                java.util.List<AgentRow> found = new java.util.ArrayList<>();
                while (rows.next()) {
                    found.add(new AgentRow(rows.getString(1), rows.getString(2), rows.getString(3)));
                }
                return found.toArray(new AgentRow[0]);
            }
        }
    }

    private static boolean runningCommandsAdvertised(String agentId) throws Exception {
        Path database = ClusterHolder.cluster.database();
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + database);
                PreparedStatement query =
                        connection.prepareStatement("SELECT running_commands_advertised FROM agent WHERE id = ?")) {
            query.setString(1, agentId);
            try (ResultSet rows = query.executeQuery()) {
                return rows.next() && rows.getInt(1) == 1;
            }
        }
    }

    private static Map<String, Object> awaitRun(ConsoleClient console, String agentId, String runId) throws Exception {
        @SuppressWarnings("unchecked")
        Map<String, Object>[] last = new Map[1];
        await().atMost(Duration.ofSeconds(60))
                .pollInterval(Duration.ofMillis(200))
                .alias("the dispatched command reaches a terminal state")
                .until(() -> {
                    HttpResponse<String> polled = console.get("/api/v1/agents/" + agentId + "/commands/runs/" + runId);
                    assertEquals(200, polled.statusCode(), polled.body());
                    last[0] = JsonPath.read(polled.body(), "$");
                    String status = String.valueOf(last[0].get("status"));
                    return !"QUEUED".equals(status) && !"RUNNING".equals(status);
                });
        return last[0];
    }

    private static List<Map<String, Object>> trailEntriesAbout(String trailBody, String agentId) {
        List<Map<String, Object>> entries = JsonPath.read(trailBody, "$.entries");
        return entries.stream()
                .filter(entry -> String.valueOf(entry.get("target")).contains(agentId))
                .toList();
    }

    private static Map<String, Object> entryWithAction(List<Map<String, Object>> entries, String action) {
        return entries.stream()
                .filter(entry -> action.equals(entry.get("action")))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no " + action + " row in this agent's trail entries: "
                        + entries.stream().map(entry -> entry.get("action")).toList()));
    }

    /**
     * The command mirror and the abort instructions are rows the gateway writes and asset-operations reads.
     * The standalone default keeps them in one JVM's memory, which is the wrong shape when the two sides are
     * two contexts over one schema, so these suites wire the same JDBC adapters the clustered profile uses.
     */
    @TestConfiguration(proxyBeanMethods = false)
    static class SharedCommandState {

        @Bean
        RunningCommandStore runningCommandStore(JdbcTemplate jdbc) {
            return new JdbcRunningCommandStore(jdbc);
        }

        @Bean
        CommandAbortStore commandAbortStore(JdbcTemplate jdbc) {
            return new JdbcCommandAbortStore(jdbc);
        }
    }

    @Test
    void theOperatorCommandRouteReportsWhatTheMachineIsRunningUntilItFinishes(@TempDir Path agentHome)
            throws Exception {
        ConsoleClient console = signIn();
        String name = "web-running-" + UUID.randomUUID().toString().substring(0, 8);
        String secret = mintCode(console, name);
        Path execRoot = Files.createDirectories(agentHome.resolve("work"));
        Path marker = execRoot.resolve("started.txt");

        Thread daemon = Thread.ofPlatform()
                .name("contract-running-daemon")
                .daemon()
                .start(() -> new AgentDaemon(settings(name, agentHome, secret, execRoot)).run());
        try {
            AgentRow agent = awaitAgent(name);
            await().atMost(Duration.ofSeconds(30))
                    .alias("the machine's session is accepted at the gateway")
                    .until(() -> runningCommandsAdvertised(agent.id()));

            String body = JSON.writeValueAsString(Map.of(
                    "argv",
                    List.of(
                            JAVA_BINARY,
                            "-cp",
                            System.getProperty("java.class.path"),
                            MarkerSleepingCommand.class.getName(),
                            marker.toString(),
                            "5"),
                    "timeoutMillis",
                    30_000L,
                    "environment",
                    Map.of(),
                    "rootId",
                    "work",
                    "relativePath",
                    "."));
            HttpResponse<String> started = console.post("/api/v1/agents/" + agent.id() + "/commands", body);
            assertEquals(202, started.statusCode(), started.body());
            String runId = ConsoleClient.field(started.body(), "runId");

            await().atMost(Duration.ofSeconds(30))
                    .alias("the child process writes its start marker")
                    .until(() -> Files.exists(marker));
            HttpResponse<String> runningView = console.get("/api/v1/agents/" + agent.id() + "/commands/runs/" + runId);
            assertEquals(200, runningView.statusCode(), runningView.body());
            String commandId = JsonPath.read(runningView.body(), "$.commandId");

            await().atMost(Duration.ofSeconds(10))
                    .pollInterval(Duration.ofMillis(100))
                    .alias("the heartbeat report reaches the mirror the operator route reads")
                    .until(() -> {
                        HttpResponse<String> listed = console.get("/api/v1/agents/" + agent.id() + "/commands");
                        assertEquals(200, listed.statusCode(), listed.body());
                        List<String> commands = JsonPath.read(listed.body(), "$.commands[*].commandId");
                        return commands.contains(commandId);
                    });

            Map<String, Object> outcome = awaitRun(console, agent.id(), runId);
            assertEquals("SUCCEEDED", outcome.get("status"), "the observed command did not finish: " + outcome);

            await().atMost(Duration.ofSeconds(15))
                    .pollInterval(Duration.ofMillis(100))
                    .alias("the finished command stops being reported as running")
                    .until(() -> {
                        HttpResponse<String> listed = console.get("/api/v1/agents/" + agent.id() + "/commands");
                        assertEquals(200, listed.statusCode(), listed.body());
                        List<String> commands = JsonPath.read(listed.body(), "$.commands[*].commandId");
                        return !commands.contains(commandId);
                    });
            HttpResponse<String> idle = console.get("/api/v1/agents/" + agent.id() + "/commands");
            assertEquals(200, idle.statusCode(), idle.body());
            assertEquals(
                    Boolean.TRUE,
                    JsonPath.read(idle.body(), "$.runningCommandsAdvertised"),
                    "the machine advertised the report, so an empty list is idle rather than unknown: " + idle.body());
        } finally {
            daemon.interrupt();
            daemon.join(Duration.ofSeconds(10));
        }
    }

    @Test
    void aCommandTheMachineReportsNoLongerRunningIsGivenUpOnWhileTheChildIsStillAlive(@TempDir Path agentHome)
            throws Exception {
        ConsoleClient console = signIn();
        String name = "web-lost-" + UUID.randomUUID().toString().substring(0, 8);
        String secret = mintCode(console, name);
        Path execRoot = Files.createDirectories(agentHome.resolve("work"));
        Path marker = execRoot.resolve("started.txt");

        Thread daemon = startDaemon(settings(name, agentHome, secret, execRoot), "contract-lost-daemon");
        try {
            AgentRow agent = awaitAgent(name);
            await().atMost(Duration.ofSeconds(30))
                    .alias("the machine's session is accepted at the gateway")
                    .until(() -> runningCommandsAdvertised(agent.id()));

            String runId = dispatchSleeping(console, agent.id(), marker, 10);
            await().atMost(Duration.ofSeconds(30))
                    .alias("the child process writes its start marker")
                    .until(() -> Files.exists(marker));
            String commandId = commandIdOf(console, agent.id(), runId);
            awaitCommandListed(console, agent.id(), commandId, true);

            AgentSessionHandler handler =
                    ClusterHolder.cluster.context("access-gateway").getBean(AgentSessionHandler.class);
            List<String> lost = reportIdleUntilGivenUp(handler, AgentId.parse(agent.id()), commandId);
            assertEquals(
                    List.of(commandId),
                    lost,
                    "two consecutive idle reports must be what declares the awaited result lost");

            Map<String, Object> outcome = awaitRun(console, agent.id(), runId);
            assertEquals("FAILED", outcome.get("status"), "the lost result did not fail the run: " + outcome);
            assertEquals("RESULT_LOST", outcome.get("failureReason"), outcome.toString());
            assertNull(outcome.get("exitCode"), "a lost result must not invent an exit code: " + outcome);
            // The verdict is about the result, not the process: the machine's honest heartbeat still names the
            // child, which is exactly why the abort route must remain reachable for it.
            awaitCommandListed(console, agent.id(), commandId, true);
        } finally {
            daemon.interrupt();
            daemon.join(Duration.ofSeconds(10));
        }
    }

    @Test
    void oneIdleReportDoesNotStopACommandTheMachineIsStillRunning(@TempDir Path agentHome) throws Exception {
        ConsoleClient console = signIn();
        String name = "web-sighted-" + UUID.randomUUID().toString().substring(0, 8);
        String secret = mintCode(console, name);
        Path execRoot = Files.createDirectories(agentHome.resolve("work"));
        Path marker = execRoot.resolve("started.txt");

        Thread daemon = startDaemon(settings(name, agentHome, secret, execRoot), "contract-sighted-daemon");
        try {
            AgentRow agent = awaitAgent(name);
            await().atMost(Duration.ofSeconds(30))
                    .alias("the machine's session is accepted at the gateway")
                    .until(() -> runningCommandsAdvertised(agent.id()));

            String runId = dispatchSleeping(console, agent.id(), marker, 6);
            await().atMost(Duration.ofSeconds(30))
                    .alias("the child process writes its start marker")
                    .until(() -> Files.exists(marker));
            String commandId = commandIdOf(console, agent.id(), runId);
            awaitCommandListed(console, agent.id(), commandId, true);

            AgentSessionHandler handler =
                    ClusterHolder.cluster.context("access-gateway").getBean(AgentSessionHandler.class);
            List<String> givenUp = LyingHeartbeat.report(handler, AgentId.parse(agent.id()), List.of());
            assertTrue(
                    givenUp.isEmpty(),
                    "one idle report is a snapshot that may predate the dispatch, not an answer: " + givenUp);

            HttpResponse<String> stillRunning = console.get("/api/v1/agents/" + agent.id() + "/commands/runs/" + runId);
            assertEquals(200, stillRunning.statusCode(), stillRunning.body());
            assertEquals(
                    "RUNNING",
                    JsonPath.read(stillRunning.body(), "$.status"),
                    "a single report gave up on a command the machine is still running");

            Map<String, Object> outcome = awaitRun(console, agent.id(), runId);
            assertEquals("SUCCEEDED", outcome.get("status"), "the command did not complete normally: " + outcome);
            assertEquals(
                    0,
                    ((Number) outcome.get("exitCode")).intValue(),
                    "the command's own result must still arrive after a report that was wrong about it");
        } finally {
            daemon.interrupt();
            daemon.join(Duration.ofSeconds(10));
        }
    }

    @Test
    void aFiledInstructionStopsAChildNobodyIsAwaitingAnymore(@TempDir Path agentHome) throws Exception {
        ConsoleClient console = signIn();
        String name = "web-filed-" + UUID.randomUUID().toString().substring(0, 8);
        String secret = mintCode(console, name);
        Path execRoot = Files.createDirectories(agentHome.resolve("work"));
        Path marker = execRoot.resolve("started.txt");

        Thread daemon = startDaemon(settings(name, agentHome, secret, execRoot), "contract-filed-daemon");
        try {
            AgentRow agent = awaitAgent(name);
            await().atMost(Duration.ofSeconds(30))
                    .alias("the machine's session is accepted at the gateway")
                    .until(() -> runningCommandsAdvertised(agent.id()));

            String runId = dispatchSleeping(console, agent.id(), marker, 30);
            await().atMost(Duration.ofSeconds(30))
                    .alias("the child process writes its start marker")
                    .until(() -> Files.exists(marker));
            String commandId = commandIdOf(console, agent.id(), runId);
            awaitCommandListed(console, agent.id(), commandId, true);

            AgentSessionHandler handler =
                    ClusterHolder.cluster.context("access-gateway").getBean(AgentSessionHandler.class);
            assertEquals(List.of(commandId), reportIdleUntilGivenUp(handler, AgentId.parse(agent.id()), commandId));
            Map<String, Object> outcome = awaitRun(console, agent.id(), runId);
            assertEquals("FAILED", outcome.get("status"), outcome.toString());
            assertEquals("RESULT_LOST", outcome.get("failureReason"), outcome.toString());
            awaitCommandListed(console, agent.id(), commandId, true);

            // What another instance does when it has no socket: leaves the instruction on the shared table.
            CommandAbortStore aborts =
                    ClusterHolder.cluster.context("access-gateway").getBean(CommandAbortStore.class);
            assertTrue(
                    aborts.request(
                            TenantId.parse(agent.tenant()),
                            AgentId.parse(agent.id()),
                            commandId,
                            "filed by another instance",
                            Instant.now()),
                    "the instruction row should be new");
            await().atMost(Duration.ofSeconds(15))
                    .pollInterval(Duration.ofMillis(100))
                    .alias("the socket owner's heartbeat delivers the filed instruction")
                    .until(() -> {
                        HttpResponse<String> instruction =
                                console.get("/api/v1/agents/" + agent.id() + "/commands/" + commandId + "/instruction");
                        assertEquals(200, instruction.statusCode(), instruction.body());
                        return "DELIVERED".equals(JsonPath.read(instruction.body(), "$.state"));
                    });
            awaitCommandListed(console, agent.id(), commandId, false);
        } finally {
            daemon.interrupt();
            daemon.join(Duration.ofSeconds(10));
        }
    }

    @Test
    void aKeyNobodyEnrolledIsRefusedBeforeItCanSendAnything() {
        KeyPair stranger = Ed25519.generate();
        URI endpoint = URI.create("ws://127.0.0.1:" + ClusterHolder.gatewayPort + SessionPaths.AGENT_SESSION);

        try (AgentSessionClient agent = new AgentSessionClient(
                endpoint, "intruder", Ed25519.encode(stranger.getPublic()), stranger.getPrivate())) {
            IllegalStateException failure =
                    assertThrows(IllegalStateException.class, () -> agent.connect(Duration.ofSeconds(10)));

            String trail = failure + " / " + failure.getCause();
            assertTrue(
                    trail.contains("rejected"),
                    "expected the control plane to reject an unenrolled key, got: " + trail);
        }
    }

    @Test
    void theSameKeyReconnectingResolvesTheSameAgentWithoutEnrollingItAgain() throws Exception {
        ConsoleClient console = signIn();
        String name = "web-reconnect-" + UUID.randomUUID().toString().substring(0, 8);
        String secret = mintCode(console, name);
        KeyPair pair = Ed25519.generate();
        OpaqueBytes publicKey = Ed25519.encode(pair.getPublic());

        HttpClient plain = HttpClient.newHttpClient();
        HttpResponse<String> enrollment = plain.send(
                HttpRequest.newBuilder(URI.create(ClusterHolder.edge + SessionPaths.AGENT_ENROLLMENT))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(
                                Map.of("code", secret, "publicKey", publicKey.toHex(), "agentVersion", "1.0.0"))))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(201, enrollment.statusCode(), enrollment.body());

        URI endpoint = URI.create("ws://127.0.0.1:" + ClusterHolder.gatewayPort + SessionPaths.AGENT_SESSION);
        HelloAck first;
        try (AgentSessionClient agent = new AgentSessionClient(endpoint, name, publicKey, pair.getPrivate())) {
            first = agent.connect(Duration.ofSeconds(15));
        }

        HelloAck second;
        try (AgentSessionClient again = new AgentSessionClient(endpoint, name, publicKey, pair.getPrivate())) {
            second = again.connect(Duration.ofSeconds(15), 3, ReconnectPolicy.standard());
        }

        AgentRow[] rows = agents(name);
        assertEquals(1, rows.length, "reconnecting must not create a second agent row");
        assertEquals(rows[0].id(), first.credentialId());
        assertEquals(
                first.credentialId(),
                second.credentialId(),
                "identity is the key pair, so reconnect must resolve the same agent");
        assertNotEquals(first.sessionId(), second.sessionId(), "each attempt opens a new session");
    }

    @Test
    void aNewSocketGenerationFencesThePreviousOwner(@TempDir Path agentHome) throws Exception {
        ConsoleClient console = signIn();
        String name = "web-fence-" + UUID.randomUUID().toString().substring(0, 8);
        String secret = mintCode(console, name);
        KeyPair pair = Ed25519.generate();
        OpaqueBytes publicKey = Ed25519.encode(pair.getPublic());
        String agentId = enrollRaw(name, secret, publicKey);

        Path execRoot = Files.createDirectories(agentHome.resolve("work"));
        ExecutionPolicy policy =
                ExecutionPolicy.enforcing(ExecRoots.parse("work=" + execRoot), ExecutionEnvironment.baseline());
        URI endpoint = URI.create("ws://127.0.0.1:" + ClusterHolder.gatewayPort + SessionPaths.AGENT_SESSION);

        try (AgentSessionClient first = new AgentSessionClient(endpoint, name, publicKey, pair.getPrivate(), policy)) {
            HelloAck firstAck = first.connect(Duration.ofSeconds(15));
            try (AgentSessionClient second =
                    new AgentSessionClient(endpoint, name, publicKey, pair.getPrivate(), policy)) {
                HelloAck secondAck = second.connect(Duration.ofSeconds(15));
                assertNotEquals(firstAck.sessionId(), secondAck.sessionId());

                CompletableFuture<Void> firstEnded = CompletableFuture.runAsync(first::awaitSessionEnd);
                firstEnded.get(15, TimeUnit.SECONDS);

                String body = JSON.writeValueAsString(Map.of(
                        "argv",
                        List.of(JAVA_BINARY, "-version"),
                        "timeoutMillis",
                        20_000L,
                        "environment",
                        Map.of(),
                        "rootId",
                        "work",
                        "relativePath",
                        "."));
                HttpResponse<String> started = console.post("/api/v1/agents/" + agentId + "/commands", body);
                assertEquals(202, started.statusCode(), started.body());
                String runId = ConsoleClient.field(started.body(), "runId");

                Map<String, Object> outcome = awaitRun(console, agentId, runId);
                assertEquals("SUCCEEDED", outcome.get("status"), "the fenced socket still answered: " + outcome);
                assertEquals(0, ((Number) outcome.get("exitCode")).intValue());
            }
        }
    }

    private static String enrollRaw(String name, String secret, OpaqueBytes publicKey) throws Exception {
        HttpResponse<String> enrollment = HttpClient.newHttpClient()
                .send(
                        HttpRequest.newBuilder(URI.create(ClusterHolder.edge + SessionPaths.AGENT_ENROLLMENT))
                                .header("Content-Type", "application/json")
                                .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(Map.of(
                                        "code", secret, "publicKey", publicKey.toHex(), "agentVersion", "1.0.0"))))
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
        assertEquals(201, enrollment.statusCode(), enrollment.body());
        return JsonPath.read(enrollment.body(), "$.agentId");
    }

    private static Thread startDaemon(AgentSettings settings, String threadName) {
        return Thread.ofPlatform().name(threadName).daemon().start(() -> new AgentDaemon(settings).run());
    }

    private static String dispatchSleeping(ConsoleClient console, String agentId, Path marker, long sleepSeconds)
            throws Exception {
        String body = JSON.writeValueAsString(Map.of(
                "argv",
                List.of(
                        JAVA_BINARY,
                        "-cp",
                        System.getProperty("java.class.path"),
                        MarkerSleepingCommand.class.getName(),
                        marker.toString(),
                        String.valueOf(sleepSeconds)),
                "timeoutMillis",
                120_000L,
                "environment",
                Map.of(),
                "rootId",
                "work",
                "relativePath",
                "."));
        HttpResponse<String> started = console.post("/api/v1/agents/" + agentId + "/commands", body);
        assertEquals(202, started.statusCode(), started.body());
        return ConsoleClient.field(started.body(), "runId");
    }

    private static String commandIdOf(ConsoleClient console, String agentId, String runId) throws Exception {
        HttpResponse<String> view = console.get("/api/v1/agents/" + agentId + "/commands/runs/" + runId);
        assertEquals(200, view.statusCode(), view.body());
        return JsonPath.read(view.body(), "$.commandId");
    }

    private static void awaitCommandListed(ConsoleClient console, String agentId, String commandId, boolean expected) {
        await().atMost(Duration.ofSeconds(15))
                .pollInterval(Duration.ofMillis(100))
                .alias("the command mirror " + (expected ? "names " : "no longer names ") + commandId)
                .until(() -> {
                    HttpResponse<String> listed = console.get("/api/v1/agents/" + agentId + "/commands");
                    assertEquals(200, listed.statusCode(), listed.body());
                    List<String> commands = JsonPath.read(listed.body(), "$.commands[*].commandId");
                    return commands.contains(commandId) == expected;
                });
    }

    /**
     * Sends dishonest idle reports until the gateway gives the awaited command up. The real daemon's own
     * heartbeat carries the true list every interval; if it lands between two lies it resets the consecutive
     * count, so a pair is retried rather than assuming the test thread owns the cadence.
     */
    private static List<String> reportIdleUntilGivenUp(AgentSessionHandler handler, AgentId agentId, String commandId) {
        for (int attempt = 0; attempt < 20; attempt++) {
            List<String> first = LyingHeartbeat.report(handler, agentId, List.of());
            if (first.contains(commandId)) {
                return first;
            }
            List<String> second = LyingHeartbeat.report(handler, agentId, List.of());
            if (second.contains(commandId)) {
                return second;
            }
        }
        throw new AssertionError("the gateway never declared command " + commandId + " lost");
    }

    private record AgentRow(String id, String name, String tenant) {}

    /** The five services this suite needs; the gateway first, because its peers call it while starting. */
    static final class ClusterHolder {

        static final ServiceCluster cluster;
        static final String edge;
        static final int gatewayPort;

        static {
            try {
                cluster = ServiceCluster.empty();
                cluster.reserve(
                        "identity-access", "pipeline-build", "asset-operations", "audit-service", "access-gateway");
                cluster.start(
                        "access-gateway",
                        AccessGatewayApplication.class,
                        new Class<?>[] {SharedCommandState.class},
                        // The spec default is a fifteen-second beat; this suite waits on the report, so it asks
                        // the gateway for a faster cadence rather than sleeping through a quarter minute.
                        "--lightningpom.agent.heartbeat-interval-millis=500");
                cluster.start(
                        "identity-access",
                        IdentityAccessApplication.class,
                        "--lightningpom.security.bootstrap-admin-login=" + LOGIN,
                        "--lightningpom.security.bootstrap-admin-password=" + PASSWORD);
                cluster.start(
                        "asset-operations", AssetOperationsApplication.class, new Class<?>[] {SharedCommandState.class
                        });
                cluster.start("pipeline-build", PipelineBuildApplication.class);
                cluster.start("audit-service", AuditServiceApplication.class);
            } catch (Exception failure) {
                throw new IllegalStateException("the agent session contract cluster did not start", failure);
            }
            edge = cluster.baseUrl("access-gateway");
            gatewayPort = Integer.parseInt(edge.substring(edge.lastIndexOf(':') + 1));
            Runtime.getRuntime().addShutdownHook(new Thread(cluster::close, "agent-session-cluster-shutdown"));
        }
    }
}
