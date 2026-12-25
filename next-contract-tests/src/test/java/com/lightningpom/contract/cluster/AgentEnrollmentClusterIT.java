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
import com.lightningpom.asset.AssetOperationsApplication;
import com.lightningpom.contract.ConsoleClient;
import com.lightningpom.credential.AgentKeyStore;
import com.lightningpom.gateway.AccessGatewayApplication;
import com.lightningpom.identity.IdentityAccessApplication;
import com.lightningpom.pipeline.PipelineBuildApplication;
import com.lightningpom.session.SessionPaths;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.file.Files;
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

/**
 * A brand-new machine joins a tenant through the shipped agent daemon, against the real multi-service cluster.
 *
 * <p>The one-time code is now minted where an operator mints it - {@code POST /api/v1/enrollment-codes} through
 * the edge, answered by pipeline-build - and the daemon is pointed at the gateway's WebSocket path rather than
 * at an in-process bean. The enrollment row is read from the shared database file both processes wrote, so the
 * assertion does not depend on either JVM's session scope.
 *
 * <p>The second half keeps its reason: a code can be spent once, so a restarted daemon that re-presented it
 * would look like an attack on its own credentials. The local marker beside the generated key is what keeps
 * that from happening.
 */
@Tag("standalone-delivery")
class AgentEnrollmentClusterIT {

    private static final String LOGIN = "cluster-owner";
    private static final String PASSWORD = "cluster-secret-1";

    @Test
    void aFreshMachineWithOneCodeBecomesAnAgentAndARestartEnrollsNobodyTwice(@TempDir Path dataDir) throws Exception {
        ConsoleClient client = signIn();
        String name = "web-fresh-" + UUID.randomUUID().toString().substring(0, 8);
        String secret = mintCode(client, name);

        Thread daemon = startDaemon(settings(name, dataDir, secret), "enrolling-daemon");
        try {
            AgentRow enrolled = awaitAgent(name);
            String storedKey =
                    new AgentKeyStore(dataDir).loadOrGenerate().publicKey().toHex();
            assertEquals(
                    storedKey,
                    enrolled.publicKey(),
                    "the row is keyed by the pair this machine generated, not by a name it declared");
            assertEquals(name, enrolled.name());
            assertEquals(
                    storedKey,
                    awaitMarker(dataDir.resolve("agent-enrolled")),
                    "the spent code is recorded next to the key it was spent for, which is what keeps the"
                            + " next restart from re-presenting a used-up credential");

            daemon.interrupt();
            daemon.join(Duration.ofSeconds(10));

            Thread again = startDaemon(settings(name, dataDir, secret), "restarted-daemon");
            try {
                // Give a restart that wrongly re-presented the code time to do it, and watch the row count.
                long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
                while (System.nanoTime() < deadline) {
                    assertEquals(
                            1,
                            agents(name).length,
                            "a restart enrolls nobody twice; the marker means the code stays unspent-again");
                    Thread.sleep(200);
                }
            } finally {
                again.interrupt();
                again.join(Duration.ofSeconds(10));
            }
        } finally {
            daemon.interrupt();
            daemon.join(Duration.ofSeconds(10));
        }
    }

    /**
     * The other side of the marker: a machine with no identity file and a code that has already been spent is
     * refused, and it must be refused quietly and finally rather than reconnecting forever. A daemon that spun
     * would look like a network problem while the actual fact is "this code is used up".
     */
    @Test
    void aSpentCodeOnAFreshMachineIsRefusedAndTheDaemonStopsRatherThanSpinning(@TempDir Path dataDir) throws Exception {
        ConsoleClient client = signIn();
        String name = "web-spent-" + UUID.randomUUID().toString().substring(0, 8);
        String secret = mintCode(client, name);

        registerOnce(secret);
        Thread daemon = startDaemon(settings(name, dataDir, secret), "spent-code-daemon");
        daemon.join(Duration.ofSeconds(20));

        assertFalse(
                daemon.isAlive(),
                "the daemon kept retrying a code that can never be spent twice; a refused credential is a"
                        + " configuration problem an operator has to notice, not a network blip");
        assertEquals(
                1,
                agents(name).length,
                "and it enrolled nobody on the way out -- the row from the first machine is still the only one");
    }

    private static String mintCode(ConsoleClient client, String agentName) throws Exception {
        HttpResponse<String> response =
                client.post("/api/v1/enrollment-codes", "{\"agentName\":\"" + agentName + "\",\"ttlSeconds\":600}");
        assertEquals(201, response.statusCode(), response.body());
        return ConsoleClient.field(response.body(), "code");
    }

    /** Spend the code through the shipped HTTP entry point, the way a machine that got here first would. */
    private static void registerOnce(String secret) throws Exception {
        String body = "{\"code\":\"" + secret + "\",\"publicKey\":\"" + "302a300506032b6570032100" + "ab".repeat(32)
                + "\",\"agentVersion\":\"1.0.0\"}";
        HttpClient client = HttpClient.newHttpClient();
        int status = client.send(
                        HttpRequest.newBuilder(URI.create(ClusterHolder.edge + SessionPaths.AGENT_ENROLLMENT))
                                .header("Content-Type", "application/json")
                                .POST(BodyPublishers.ofString(body))
                                .build(),
                        BodyHandlers.discarding())
                .statusCode();
        assertEquals(201, status, "the first machine must have been enrolled");
    }

    private static AgentSettings settings(String name, Path dataDir, String secret) {
        return new AgentSettings(
                URI.create("ws://127.0.0.1:" + ClusterHolder.gatewayPort + SessionPaths.AGENT_SESSION),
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
                "",
                AgentSettings.EXEC_POLICY_SHADOW,
                null,
                false);
    }

    private static Thread startDaemon(AgentSettings settings, String threadName) {
        return Thread.ofPlatform().name(threadName).daemon().start(() -> new AgentDaemon(settings).run());
    }

    private static ConsoleClient signIn() throws Exception {
        ConsoleClient client = new ConsoleClient(ClusterHolder.edge);
        assertEquals(200, client.signIn(LOGIN, PASSWORD).statusCode());
        return client;
    }

    /**
     * The machines named exactly this, read from the shared file both processes wrote. Keyed by name rather
     * than counted across the tenant: another suite's machine lives in the same shared schema, and this
     * suite's claim is about its own machine.
     */
    private static AgentRow[] agents(String name) throws Exception {
        Path database = ClusterHolder.cluster.database();
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + database);
                PreparedStatement query =
                        connection.prepareStatement("SELECT public_key, name FROM agent WHERE name = ?")) {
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

    private record AgentRow(String publicKey, String name) {}

    /**
     * The marker is awaited rather than sampled once: the row appears inside the enrollment request, while the
     * marker is written by the machine afterwards, once the response comes back.
     */
    private static String awaitMarker(Path marker) throws IOException {
        await().atMost(Duration.ofSeconds(30))
                .alias("no enrollment marker at " + marker)
                .until(() -> {
                    try {
                        return !Files.readString(marker).trim().isEmpty();
                    } catch (IOException _) {
                        return false;
                    }
                });
        return Files.readString(marker).trim();
    }

    /** The three services this suite needs, started once for the class. */
    static final class ClusterHolder {

        static final ServiceCluster cluster;
        static final String edge;
        static final int gatewayPort;

        static {
            try {
                cluster = ServiceCluster.empty();
                // Reserve every address up front: pipeline-build calls the gateway while it is still starting.
                cluster.reserve("identity-access", "pipeline-build", "asset-operations", "access-gateway");
                // The gateway first: pipeline-build and asset-operations both call it while they are still
                // starting, so its address has to be reachable rather than merely configured.
                cluster.start("access-gateway", AccessGatewayApplication.class);
                cluster.start(
                        "identity-access",
                        IdentityAccessApplication.class,
                        "--lightningpom.security.bootstrap-admin-login=" + LOGIN,
                        "--lightningpom.security.bootstrap-admin-password=" + PASSWORD);
                cluster.start("asset-operations", AssetOperationsApplication.class);
                cluster.start("pipeline-build", PipelineBuildApplication.class);
            } catch (Exception failure) {
                throw new IllegalStateException("the agent contract cluster did not start", failure);
            }
            edge = cluster.baseUrl("access-gateway");
            gatewayPort = Integer.parseInt(edge.substring(edge.lastIndexOf(':') + 1));
            Runtime.getRuntime().addShutdownHook(new Thread(cluster::close, "agent-contract-cluster-shutdown"));
        }
    }
}
