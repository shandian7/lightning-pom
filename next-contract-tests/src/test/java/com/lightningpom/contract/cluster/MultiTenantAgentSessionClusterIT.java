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
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.jayway.jsonpath.JsonPath;
import com.lightningpom.agent.exec.ExecRoots;
import com.lightningpom.agent.exec.ExecutionEnvironment;
import com.lightningpom.agent.exec.ExecutionPolicy;
import com.lightningpom.agent.session.AgentSessionClient;
import com.lightningpom.asset.AssetOperationsApplication;
import com.lightningpom.audit.AuditServiceApplication;
import com.lightningpom.contract.ConsoleClient;
import com.lightningpom.core.port.CommandAbortStore;
import com.lightningpom.core.port.RunningCommandStore;
import com.lightningpom.credential.Ed25519;
import com.lightningpom.gateway.AccessGatewayApplication;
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
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * A machine enrolled in the <em>second</em> tenant on the real cluster, and the isolation that only exists once
 * there is a second tenant to be isolated from.
 *
 * <p>Tenant creation and selection go through the identity routes the console calls; the enrollment code and the
 * enrollment itself go through pipeline-build; the command runs through asset-operations and the gateway's
 * socket. The founder's original tenant cannot reach the machine: the command route answers the deliberate
 * unreachable 503 rather than a 404 that would confirm the id exists somewhere else.
 */
@Tag("standalone-delivery")
class MultiTenantAgentSessionClusterIT {

    private static final String LOGIN = "cluster-owner";
    private static final String PASSWORD = "cluster-secret-1";
    private static final String STANDALONE = "00000000-0000-0000-0000-000000000001";
    private static final String JAVA_BINARY =
            ProcessHandle.current().info().command().orElse("java");

    @Test
    void aMachineEnrolledInTheSecondTenantServesOnlyThatTenant() throws Exception {
        ConsoleClient console = signIn();
        String displayName = "plant edge " + UUID.randomUUID().toString().substring(0, 8);
        HttpResponse<String> created = console.post("/api/v1/tenants", "{\"displayName\":\"" + displayName + "\"}");
        assertEquals(200, created.statusCode(), created.body());
        String abroad = JsonPath.read(created.body(), "$.tenant");

        HttpResponse<String> selected =
                console.write("POST", "/api/v1/tenants/select", "{\"tenant\":\"" + abroad + "\"}");
        assertEquals(200, selected.statusCode(), selected.body());
        List<String> roles = JsonPath.read(selected.body(), "$.roles");
        assertEquals(List.of("OWNER"), roles);

        ResponseEntityLike tenants = tenants(console);
        assertTrue(tenants.body().contains(displayName), tenants.body());

        String name = "edge-abroad-" + UUID.randomUUID().toString().substring(0, 8);
        String secret = mintCode(console, name);
        KeyPair pair = Ed25519.generate();
        OpaqueBytes publicKey = Ed25519.encode(pair.getPublic());
        String agentId = enroll(name, secret, publicKey.toHex());

        Path execRoot = Files.createTempDirectory("lp-multitenant-exec-root");
        execRoot.toFile().deleteOnExit();
        ExecutionPolicy policy =
                ExecutionPolicy.enforcing(ExecRoots.parse("work=" + execRoot), ExecutionEnvironment.baseline());

        try (AgentSessionClient agent =
                new AgentSessionClient(endpoint(), name, publicKey, pair.getPrivate(), policy)) {
            HelloAck ack = agent.connect(Duration.ofSeconds(15));
            assertEquals(
                    agentId,
                    ack.credentialId(),
                    "the session resolves through the global key lookup and lands in the tenant that enrolled it");

            Map<String, Object> outcome = runToCompletion(console, agentId);
            assertEquals("SUCCEEDED", outcome.get("status"), outcome.toString());
            assertEquals(0, ((Number) outcome.get("exitCode")).intValue());
        }

        HttpResponse<String> trail = console.get("/api/v1/audit/trail?limit=100");
        assertEquals(200, trail.statusCode(), trail.body());
        assertEquals(
                List.of(
                        "identity.tenant.create",
                        "identity.tenant.select",
                        "enrollment.code.create",
                        "agent.register",
                        "command.dispatch"),
                actions(trail.body()),
                "one tenant's history reads in order on its own chain: founded, entered, a code minted, "
                        + "a machine enrolled into it, a command run on that machine");

        // Back in the tenant the founder started in: the machine cannot be addressed, and the row is not
        // readable through that tenant either.
        HttpResponse<String> switched =
                console.write("POST", "/api/v1/tenants/select", "{\"tenant\":\"" + STANDALONE + "\"}");
        assertEquals(200, switched.statusCode(), switched.body());

        HttpResponse<String> refused = console.post(
                "/api/v1/agents/" + agentId + "/commands",
                "{\"argv\":[\"" + JAVA_BINARY + "\",\"-version\"],\"timeoutMillis\":5000,\"environment\":{}}");
        assertEquals(503, refused.statusCode(), refused.body());
        assertTrue(refused.body().contains("AGENT_UNREACHABLE"), refused.body());
        assertEquals(0, agentRowsInTenant(STANDALONE, agentId), "the row is visible from the other tenant");

        HttpResponse<String> standaloneTrail = console.get("/api/v1/audit/trail?limit=100");
        assertEquals(200, standaloneTrail.statusCode(), standaloneTrail.body());
        assertFalse(
                standaloneTrail.body().contains(agentId),
                "nothing about the machine was written into the tenant the founder came from: "
                        + standaloneTrail.body());
    }

    private static ConsoleClient signIn() throws Exception {
        ConsoleClient client = new ConsoleClient(ClusterHolder.edge);
        assertEquals(200, client.signIn(LOGIN, PASSWORD).statusCode());
        return client;
    }

    private static ResponseEntityLike tenants(ConsoleClient console) throws Exception {
        HttpResponse<String> answer = console.get("/api/v1/tenants");
        assertEquals(200, answer.statusCode(), answer.body());
        return new ResponseEntityLike(answer.body());
    }

    private static String mintCode(ConsoleClient client, String agentName) throws Exception {
        HttpResponse<String> response =
                client.post("/api/v1/enrollment-codes", "{\"agentName\":\"" + agentName + "\",\"ttlSeconds\":600}");
        assertEquals(201, response.statusCode(), response.body());
        return ConsoleClient.field(response.body(), "code");
    }

    private static String enroll(String name, String secret, String publicKeyHex) throws Exception {
        HttpResponse<String> answer = HttpClient.newHttpClient()
                .send(
                        HttpRequest.newBuilder(URI.create(ClusterHolder.edge + SessionPaths.AGENT_ENROLLMENT))
                                .header("Content-Type", "application/json")
                                .POST(HttpRequest.BodyPublishers.ofString("{\"code\":\"" + secret
                                        + "\",\"publicKey\":\"" + publicKeyHex + "\",\"agentVersion\":\"1.0.0\"}"))
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
        assertEquals(201, answer.statusCode(), answer.body());
        return JsonPath.read(answer.body(), "$.agentId");
    }

    private static Map<String, Object> runToCompletion(ConsoleClient console, String agentId) throws Exception {
        HttpResponse<String> started = console.post(
                "/api/v1/agents/" + agentId + "/commands",
                "{\"argv\":[\"" + JAVA_BINARY + "\",\"-version\"],\"timeoutMillis\":20000,"
                        + "\"environment\":{},\"rootId\":\"work\",\"relativePath\":\".\"}");
        assertEquals(202, started.statusCode(), started.body());
        String runId = ConsoleClient.field(started.body(), "runId");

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

    private static List<String> actions(String trailBody) {
        List<Map<String, Object>> entries = JsonPath.read(trailBody, "$.entries");
        java.util.List<String> oldestFirst = new java.util.ArrayList<>();
        for (int i = entries.size() - 1; i >= 0; i--) {
            oldestFirst.add(String.valueOf(entries.get(i).get("action")));
        }
        return oldestFirst;
    }

    private static int agentRowsInTenant(String tenantId, String agentId) throws Exception {
        Path database = ClusterHolder.cluster.database();
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + database);
                PreparedStatement query =
                        connection.prepareStatement("SELECT COUNT(*) FROM agent WHERE tenant_id = ? AND id = ?")) {
            query.setString(1, tenantId);
            query.setString(2, agentId);
            try (ResultSet rows = query.executeQuery()) {
                return rows.next() ? rows.getInt(1) : 0;
            }
        }
    }

    private static URI endpoint() {
        return URI.create("ws://127.0.0.1:" + ClusterHolder.gatewayPort + SessionPaths.AGENT_SESSION);
    }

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

    private record ResponseEntityLike(String body) {}

    static final class ClusterHolder {

        static final ServiceCluster cluster;
        static final String edge;
        static final int gatewayPort;

        static {
            try {
                cluster = ServiceCluster.empty();
                cluster.reserve(
                        "access-gateway", "identity-access", "asset-operations", "pipeline-build", "audit-service");
                cluster.start(
                        "access-gateway", AccessGatewayApplication.class, new Class<?>[] {SharedCommandState.class});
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
                throw new IllegalStateException("the multi-tenant contract cluster did not start", failure);
            }
            edge = cluster.baseUrl("access-gateway");
            gatewayPort = Integer.parseInt(edge.substring(edge.lastIndexOf(':') + 1));
            Runtime.getRuntime().addShutdownHook(new Thread(cluster::close, "multi-tenant-contract-cluster-shutdown"));
        }
    }
}
