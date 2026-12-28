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
import static org.junit.jupiter.api.Assertions.assertFalse;

import com.lightningpom.agent.AgentDaemon;
import com.lightningpom.agent.AgentSettings;
import com.lightningpom.agent.file.FileRoots;
import com.lightningpom.agent.session.AgentSessionClient;
import com.lightningpom.asset.AssetOperationsApplication;
import com.lightningpom.contract.ConsoleClient;
import com.lightningpom.core.port.CommandAbortStore;
import com.lightningpom.core.port.RunningCommandStore;
import com.lightningpom.credential.AgentKeyStore;
import com.lightningpom.gateway.AccessGatewayApplication;
import com.lightningpom.identity.IdentityAccessApplication;
import com.lightningpom.pipeline.PipelineBuildApplication;
import com.lightningpom.platform.infra.jdbc.abort.JdbcCommandAbortStore;
import com.lightningpom.platform.infra.jdbc.abort.JdbcRunningCommandStore;
import com.lightningpom.session.SessionPaths;
import java.net.URI;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Proves the shipped entry point does what the entry point is for on the real cluster: after its session is
 * lost, the daemon comes back on its own and is still the same agent.
 *
 * <p>The displacement uses the real key on purpose. Two sessions presenting one key are the same agent, and
 * the gateway keeps the newest; this is a failover test, not an attack test.
 */
@Tag("standalone-delivery")
class AgentDaemonReconnectClusterIT {

    private static final String LOGIN = "cluster-owner";
    private static final String PASSWORD = "cluster-secret-1";
    private static final String JAVA_BINARY =
            ProcessHandle.current().info().command().orElse("java");

    @Test
    void daemonComesBackAfterItsSessionIsDisplaced(@TempDir Path dataDir) throws Exception {
        ConsoleClient console = signIn();
        String name = "web-daemon-" + UUID.randomUUID().toString().substring(0, 8);
        String secret = mintCode(console, name);
        Thread daemon = startDaemon(settings(name, dataDir, secret), "daemon-under-test");

        try {
            AgentRow agent = awaitAgent(name);
            awaitAdvertised(agent.id());

            dispatchUntil(console, agent.id(), "daemon under test");

            // The daemon notices the close and reconnects immediately, so a displacing handshake can lose the
            // race for the newest session and be closed before its acknowledgement. Ten back-to-back attempts
            // lost every race once, so retry on a bounded clock with a small pause between attempts instead.
            URI endpoint = endpoint();
            await().atMost(Duration.ofSeconds(15))
                    .pollInterval(Duration.ofMillis(50))
                    .alias("the daemon's session could not be displaced")
                    .until(() -> {
                        try (AgentSessionClient displacing = new AgentSessionClient(
                                endpoint,
                                name,
                                new AgentKeyStore(dataDir).loadOrGenerate().publicKey(),
                                new AgentKeyStore(dataDir).loadOrGenerate().privateKey())) {
                            displacing.connect(Duration.ofSeconds(20));
                            return true;
                        } catch (IllegalStateException raced) {
                            // The daemon reconnected first and took the session back before the acknowledgement.
                            return false;
                        }
                    });

            dispatchUntil(console, agent.id(), "daemon after displacement");
            assertEquals(1, agents(name).length, "reconnection must not enroll a second agent");
        } finally {
            stop(daemon);
        }
    }

    /**
     * A machine that is connected and doing nothing is the common case, and it is the case the fleet list gets
     * wrong if nothing beats: the row would keep the timestamp of the last command. This asserts the pair -- the
     * daemon sends beats on its own, and the gateway turns one into last-seen.
     */
    @Test
    void anIdleDaemonKeepsItsLastSeenMoving(@TempDir Path dataDir) throws Exception {
        ConsoleClient console = signIn();
        String name = "web-idle-" + UUID.randomUUID().toString().substring(0, 8);
        String secret = mintCode(console, name);
        Thread daemon = startDaemon(settings(name, dataDir, secret), "idle-daemon");

        try {
            AgentRow agent = awaitAgent(name);
            awaitAdvertised(agent.id());
            dispatchUntil(console, agent.id(), "idle daemon");
            long afterDispatch = lastSeen(agent.id());

            await().atMost(Duration.ofSeconds(10))
                    .pollInterval(Duration.ofMillis(200))
                    .alias("an idle agent's last-seen never moved: no heartbeat reached the store")
                    .until(() -> lastSeen(agent.id()) > afterDispatch);
        } finally {
            stop(daemon);
        }
    }

    private static AgentSettings settings(String name, Path dataDir, String secret) {
        return new AgentSettings(
                endpoint(),
                name,
                dataDir,
                Duration.ofSeconds(20),
                false,
                "",
                FileRoots.DEFAULT_MAX_FILE_BYTES,
                AgentSettings.DEFAULT_SERVICE_LOG_QUOTA_BYTES,
                secret,
                null,
                null,
                null,
                "work=" + dataDir,
                AgentSettings.EXEC_POLICY_ENFORCE,
                null,
                false);
    }

    private static URI endpoint() {
        return URI.create("ws://127.0.0.1:" + ClusterHolder.gatewayPort + SessionPaths.AGENT_SESSION);
    }

    /**
     * The daemon owns the only session for this key, so an accepted dispatch is the observable proof that it is
     * connected; retry until the reconnect window closes.
     */
    private static void dispatchUntil(ConsoleClient console, String agentId, String label) {
        await().atMost(Duration.ofSeconds(30))
                .pollInterval(Duration.ofMillis(300))
                .alias(label)
                .until(() -> {
                    try {
                        HttpResponse<String> answer = console.post(
                                "/api/v1/agents/" + agentId + "/commands",
                                "{\"argv\":[\"" + JAVA_BINARY + "\",\"-version\"],\"timeoutMillis\":20000,"
                                        + "\"environment\":{},\"rootId\":\"work\",\"relativePath\":\".\"}");
                        if (answer.statusCode() == 202) {
                            return true;
                        }
                        if (answer.statusCode() == 503) {
                            return false;
                        }
                        throw new AssertionError(
                                "unexpected dispatch answer " + answer.statusCode() + ": " + answer.body());
                    } catch (Exception unreachable) {
                        return false;
                    }
                });
    }

    private static Thread startDaemon(AgentSettings settings, String threadName) {
        return Thread.ofPlatform().name(threadName).daemon().start(() -> new AgentDaemon(settings).run());
    }

    private static void stop(Thread daemon) throws InterruptedException {
        daemon.interrupt();
        daemon.join(Duration.ofSeconds(10));
        assertFalse(daemon.isAlive(), "the daemon ignored its interrupt and is still running");
    }

    private static String mintCode(ConsoleClient client, String agentName) throws Exception {
        HttpResponse<String> response =
                client.post("/api/v1/enrollment-codes", "{\"agentName\":\"" + agentName + "\",\"ttlSeconds\":600}");
        assertEquals(201, response.statusCode(), response.body());
        return ConsoleClient.field(response.body(), "code");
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

    private static void awaitAdvertised(String agentId) {
        await().atMost(Duration.ofSeconds(30))
                .alias("the machine's session is accepted at the gateway")
                .until(() -> runningCommandsAdvertised(agentId));
    }

    private static AgentRow[] agents(String name) throws Exception {
        Path database = ClusterHolder.cluster.database();
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + database);
                PreparedStatement query = connection.prepareStatement("SELECT id, name FROM agent WHERE name = ?")) {
            query.setString(1, name);
            try (ResultSet rows = query.executeQuery()) {
                java.util.List<AgentRow> found = new java.util.ArrayList<>();
                while (rows.next()) {
                    found.add(new AgentRow(rows.getString(1), rows.getString(2)));
                }
                return found.toArray(new AgentRow[0]);
            }
        }
    }

    private static boolean runningCommandsAdvertised(String agentId) throws Exception {
        return readLong("SELECT running_commands_advertised FROM agent WHERE id = ?", agentId) == 1;
    }

    private static long lastSeen(String agentId) throws Exception {
        return readLong("SELECT last_seen_at_epoch_millis FROM agent WHERE id = ?", agentId);
    }

    private static long readLong(String sql, String id) throws Exception {
        Path database = ClusterHolder.cluster.database();
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + database);
                PreparedStatement query = connection.prepareStatement(sql)) {
            query.setString(1, id);
            try (ResultSet rows = query.executeQuery()) {
                return rows.next() ? rows.getLong(1) : 0L;
            }
        }
    }

    private record AgentRow(String id, String name) {}

    /**
     * The command mirror and abort instructions are rows the gateway writes and asset-operations reads. The
     * standalone default keeps them in one JVM's memory, so this suite wires the JDBC adapters the clustered
     * profile uses - the same shape AgentSessionClusterIT does.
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

    static final class ClusterHolder {

        static final ServiceCluster cluster;
        static final String edge;
        static final int gatewayPort;

        static {
            try {
                cluster = ServiceCluster.empty();
                cluster.reserve("identity-access", "pipeline-build", "asset-operations", "access-gateway");
                cluster.start(
                        "access-gateway",
                        AccessGatewayApplication.class,
                        new Class<?>[] {SharedCommandState.class},
                        // Short enough that a test can watch a beat land; the agent takes its interval from HELLO_ACK.
                        "--lightningpom.agent.heartbeat-interval-millis=200");
                cluster.start(
                        "identity-access",
                        IdentityAccessApplication.class,
                        "--lightningpom.security.bootstrap-admin-login=" + LOGIN,
                        "--lightningpom.security.bootstrap-admin-password=" + PASSWORD);
                cluster.start(
                        "asset-operations", AssetOperationsApplication.class, new Class<?>[] {SharedCommandState.class
                        });
                cluster.start("pipeline-build", PipelineBuildApplication.class);
            } catch (Exception failure) {
                throw new IllegalStateException("the daemon reconnect contract cluster did not start", failure);
            }
            edge = cluster.baseUrl("access-gateway");
            gatewayPort = Integer.parseInt(edge.substring(edge.lastIndexOf(':') + 1));
            Runtime.getRuntime()
                    .addShutdownHook(new Thread(cluster::close, "daemon-reconnect-contract-cluster-shutdown"));
        }
    }
}
