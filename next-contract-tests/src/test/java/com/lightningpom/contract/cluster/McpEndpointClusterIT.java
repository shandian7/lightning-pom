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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.ai.AiKnowledgeApplication;
import com.lightningpom.ai.controlplane.mcp.McpSessionStore;
import com.lightningpom.asset.AssetOperationsApplication;
import com.lightningpom.contract.ConsoleClient;
import com.lightningpom.core.security.Role;
import com.lightningpom.gateway.AccessGatewayApplication;
import com.lightningpom.identity.IdentityAccessApplication;
import com.lightningpom.observability.ObservabilityApplication;
import com.lightningpom.pipeline.PipelineBuildApplication;
import com.lightningpom.system.SystemConfigApplication;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The MCP endpoint over the real HTTP chain: the gateway forwards the Bearer-only transport to aigc,
 * the token is admitted against the shared client table, and the built-in tool that speaks for another
 * service reaches asset-operations over its internal door.
 *
 * <p>Replaces the single-context suite: the client is registered through the console route in aigc,
 * and {@code list_scripts} proves the aigc process can answer a tool whose rows belong to
 * asset-operations.
 */
@Tag("standalone-delivery")
class McpEndpointClusterIT {

    private static final String LOGIN = "cluster-owner";
    private static final String PASSWORD = "cluster-secret-1";

    private final HttpClient http =
            HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    @Test
    void initializeMintsASessionAndTheSessionGatesTheRestOfTheProtocol() throws Exception {
        String token = register(Role.OBSERVER);

        HttpResponse<String> init = post(token, null, json("initialize", 1, null), "application/json");
        assertEquals(200, init.statusCode(), init.body());
        String session = init.headers()
                .firstValue(McpSessionStore.HEADER)
                .orElseThrow(() -> new AssertionError("initialize did not return Mcp-Session-Id"));
        assertTrue(init.body().contains("\"protocolVersion\":\"2025-06-18\""));

        HttpResponse<String> list = post(token, session, json("tools/list", 2, null), "application/json");
        assertEquals(200, list.statusCode());
        assertTrue(list.body().contains("\"tools\""));
        assertTrue(list.body().contains("list_assets"));
        assertTrue(list.body().contains("dispatch_command"));
        assertTrue(list.body().contains("docker_exec"));

        HttpResponse<String> call = post(
                token,
                session,
                "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/call\",\"params\":"
                        + "{\"name\":\"list_scripts\",\"arguments\":{}}}",
                "application/json");
        assertEquals(200, call.statusCode(), call.body());
        assertTrue(call.body().contains("\"isError\":false"), call.body());

        HttpResponse<String> pipelines = post(
                token,
                session,
                "{\"jsonrpc\":\"2.0\",\"id\":30,\"method\":\"tools/call\",\"params\":"
                        + "{\"name\":\"list_pipelines\",\"arguments\":{}}}",
                "application/json");
        assertEquals(200, pipelines.statusCode(), pipelines.body());
        assertTrue(pipelines.body().contains("\"isError\":false"), pipelines.body());

        Instant to = Instant.now();
        HttpResponse<String> metrics = post(
                token,
                session,
                "{\"jsonrpc\":\"2.0\",\"id\":31,\"method\":\"tools/call\",\"params\":"
                        + "{\"name\":\"node_metrics\",\"arguments\":{\"agentId\":\""
                        + UUID.randomUUID()
                        + "\",\"from\":\"" + to.minusSeconds(300) + "\",\"to\":\"" + to + "\"}}}",
                "application/json");
        assertEquals(200, metrics.statusCode(), metrics.body());
        assertTrue(metrics.body().contains("\"isError\":true"), metrics.body());
        assertTrue(metrics.body().contains("no machine"), metrics.body());

        HttpResponse<String> noSession = post(token, null, json("tools/list", 4, null), "application/json");
        assertEquals(400, noSession.statusCode());
        assertTrue(noSession.body().contains("Mcp-Session-Id"));

        HttpResponse<String> wrongSession =
                post(token, UUID.randomUUID().toString(), json("tools/list", 5, null), "application/json");
        assertEquals(400, wrongSession.statusCode());
    }

    @Test
    void aWritePreviewMintsAConfirmationAndAConfirmWithoutItFailsInsideTheResult() throws Exception {
        String token = register(Role.OPERATOR);
        String session = initialize(token);

        HttpResponse<String> preview = post(
                token,
                session,
                "{\"jsonrpc\":\"2.0\",\"id\":6,\"method\":\"tools/call\",\"params\":"
                        + "{\"name\":\"dispatch_command\",\"arguments\":{\"agentId\":\""
                        + UUID.randomUUID()
                        + "\",\"argv\":[\"echo\",\"ok\"],\"confirm\":false}}}",
                "application/json");
        assertEquals(200, preview.statusCode());
        assertTrue(preview.body().contains("confirmationToken"));
        assertTrue(preview.body().contains("\"isError\":false"));

        HttpResponse<String> confirmWithoutToken = post(
                token,
                session,
                "{\"jsonrpc\":\"2.0\",\"id\":7,\"method\":\"tools/call\",\"params\":"
                        + "{\"name\":\"dispatch_command\",\"arguments\":{\"agentId\":\""
                        + UUID.randomUUID()
                        + "\",\"argv\":[\"echo\",\"ok\"],\"confirm\":true}}}",
                "application/json");
        assertEquals(200, confirmWithoutToken.statusCode());
        assertTrue(confirmWithoutToken.body().contains("\"isError\":true"));
    }

    @Test
    void anInvalidTokenNeverReachesTheProtocol() throws Exception {
        HttpResponse<String> refused = post("lpmcp.not-a-token", null, json("initialize", 8, null), "application/json");

        assertEquals(401, refused.statusCode());
        assertTrue(refused.body().contains("MCP_TOKEN_REFUSED"));
    }

    @Test
    void aClientThatAsksForSseGetsOneMessageEvent() throws Exception {
        String token = register(Role.OBSERVER);

        HttpResponse<String> init = post(token, null, json("initialize", 9, null), "text/event-stream");
        assertEquals(200, init.statusCode(), init.body());
        assertTrue(init.headers().firstValue("content-type").orElse("").contains("text/event-stream"));
        assertTrue(init.body().startsWith("event: message\n"));
        assertTrue(init.body().contains("\"protocolVersion\":\"2025-06-18\""));
        String session = init.headers()
                .firstValue(McpSessionStore.HEADER)
                .orElseThrow(() -> new AssertionError("initialize did not return Mcp-Session-Id"));

        HttpResponse<String> ping = post(token, session, json("ping", 10, null), "text/event-stream");
        assertEquals(200, ping.statusCode());
        assertTrue(ping.body().startsWith("event: message\n"));
        assertFalse(ping.body().contains("\"error\""));
    }

    @Test
    void theInitializedNotificationIsAcceptedWithNoBody() throws Exception {
        String token = register(Role.OBSERVER);
        String session = initialize(token);

        HttpResponse<String> notified = post(
                token, session, "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}", "application/json");

        assertEquals(202, notified.statusCode());
        assertTrue(notified.body().isEmpty());
    }

    @Test
    void anUnknownMethodIsAJsonRpcErrorAfterTheSessionCheck() throws Exception {
        String token = register(Role.OBSERVER);
        String session = initialize(token);

        HttpResponse<String> response = post(token, session, json("no/such/method", 11, null), "application/json");

        assertEquals(200, response.statusCode());
        assertTrue(response.body().contains("\"code\":-32601"));
    }

    private String initialize(String token) throws Exception {
        HttpResponse<String> init = post(token, null, json("initialize", 0, null), "application/json");
        assertEquals(200, init.statusCode(), init.body());
        return init.headers()
                .firstValue(McpSessionStore.HEADER)
                .orElseThrow(() -> new AssertionError("initialize did not return Mcp-Session-Id"));
    }

    /** Mints a client token through the operator route, the way an MCP client actually gets one. */
    private String register(Role role) throws Exception {
        ConsoleClient owner = signIn();
        String clientId = "mcp-" + UUID.randomUUID().toString().substring(0, 8);
        HttpResponse<String> created = owner.post(
                "/api/v1/mcp-clients",
                "{\"name\":\"contract " + clientId + "\",\"clientId\":\"" + clientId + "\",\"role\":\"" + role.name()
                        + "\"}");
        assertEquals(201, created.statusCode(), created.body());
        return ConsoleClient.field(created.body(), "token");
    }

    private static ConsoleClient signIn() throws Exception {
        ConsoleClient client = new ConsoleClient(ClusterHolder.edge);
        assertEquals(200, client.signIn(LOGIN, PASSWORD).statusCode());
        return client;
    }

    private static String json(String method, int id, String params) {
        return "{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"method\":\"" + method + "\""
                + (params == null ? "" : ",\"params\":" + params) + "}";
    }

    private HttpResponse<String> post(String token, String session, String body, String accept) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(ClusterHolder.edge + "/api/v1/mcp"))
                .timeout(Duration.ofSeconds(10))
                .header("Authorization", "Bearer " + token)
                .header("Content-Type", "application/json")
                .header("Accept", accept)
                .POST(HttpRequest.BodyPublishers.ofString(body));
        if (session != null) {
            request.header(McpSessionStore.HEADER, session);
        }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    static final class ClusterHolder {

        static final ServiceCluster cluster;
        static final String edge;

        static {
            try {
                cluster = ServiceCluster.empty();
                cluster.reserve(
                        "access-gateway",
                        "identity-access",
                        "system-config",
                        "asset-operations",
                        "pipeline-build",
                        "observability",
                        "aigc");
                cluster.start("access-gateway", AccessGatewayApplication.class);
                cluster.start(
                        "identity-access",
                        IdentityAccessApplication.class,
                        "--lightningpom.security.bootstrap-admin-login=" + LOGIN,
                        "--lightningpom.security.bootstrap-admin-password=" + PASSWORD);
                cluster.start("system-config", SystemConfigApplication.class);
                cluster.start("asset-operations", AssetOperationsApplication.class);
                cluster.start("pipeline-build", PipelineBuildApplication.class);
                cluster.start("observability", ObservabilityApplication.class);
                cluster.start("aigc", AiKnowledgeApplication.class);
            } catch (Exception failure) {
                throw new IllegalStateException("the MCP contract cluster did not start", failure);
            }
            edge = cluster.baseUrl("access-gateway");
            Runtime.getRuntime().addShutdownHook(new Thread(cluster::close, "mcp-contract-cluster-shutdown"));
        }
    }
}
