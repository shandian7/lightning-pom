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
import com.lightningpom.contract.ConsoleClient;
import com.lightningpom.gateway.AccessGatewayApplication;
import com.lightningpom.identity.IdentityAccessApplication;
import java.net.http.HttpResponse;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The outbound MCP server management API on the real cluster: identity owns the session, the gateway forwards
 * the console routes, and aigc owns the tenant-scoped CRUD and the sealed header values.
 *
 * <p>Replaces the single-context suite: the browser contract (session cookie, CSRF header, error codes) is
 * driven over the wire rather than inside one JVM.
 */
@Tag("standalone-delivery")
class McpServerClusterIT {

    private static final String LOGIN = "cluster-owner";
    private static final String PASSWORD = "cluster-secret-1";
    private static final String SECRET = "super-secret-token";

    private ConsoleClient console() {
        return new ConsoleClient(ClusterHolder.edge);
    }

    @Test
    void theManagementApiRefusesAnAnonymousCaller() throws Exception {
        HttpResponse<String> refused = console().get("/api/v1/mcp-servers");

        assertEquals(401, refused.statusCode(), refused.body());
    }

    @Test
    void anOwnerCreatesReadsUpdatesAndDeletesAServerWithoutItsHeaderValue() throws Exception {
        ConsoleClient client = console();
        assertEquals(200, client.signIn(LOGIN, PASSWORD).statusCode());

        HttpResponse<String> created = client.post("/api/v1/mcp-servers", body("Production ops"));
        assertEquals(201, created.statusCode(), created.body());
        assertFalse(created.body().contains(SECRET), "the Header value must never be echoed");
        assertTrue(created.body().contains("\"hasHeaders\":true"));
        assertTrue(created.body().contains("Authorization"));
        String id = ConsoleClient.field(created.body(), "id");

        HttpResponse<String> page = client.get("/api/v1/mcp-servers?current=1&size=10");
        assertEquals(200, page.statusCode(), page.body());
        assertTrue(page.body().contains("Production ops"));
        assertTrue(page.body().contains("\"total\":1"));

        HttpResponse<String> detail = client.get("/api/v1/mcp-servers/" + id);
        assertEquals(200, detail.statusCode(), detail.body());
        assertEquals("Production ops", ConsoleClient.field(detail.body(), "name"));

        HttpResponse<String> tools = client.get("/api/v1/mcp-servers/" + id + "/tools?current=1&size=10");
        assertEquals(200, tools.statusCode(), tools.body());
        assertTrue(tools.body().contains("\"total\":0"));

        HttpResponse<String> selectable = client.get("/api/v1/mcp-servers/selectable");
        assertEquals(200, selectable.statusCode(), selectable.body());
        assertEquals("[]", selectable.body().trim());

        // An update without headers keeps the sealed value; an empty object clears it.
        HttpResponse<String> renamed = client.write(
                "PUT",
                "/api/v1/mcp-servers/" + id,
                "{\"name\":\"Production ops v2\",\"url\":\"https://mcp.example.com/mcp\",\"enabled\":true}");
        assertEquals(200, renamed.statusCode(), renamed.body());
        assertEquals("Production ops v2", ConsoleClient.field(renamed.body(), "name"));
        assertTrue(renamed.body().contains("\"hasHeaders\":true"));

        HttpResponse<String> cleared = client.write(
                "PUT",
                "/api/v1/mcp-servers/" + id,
                "{\"name\":\"Production ops v2\",\"url\":\"https://mcp.example.com/mcp\","
                        + "\"headers\":{},\"enabled\":true}");
        assertEquals(200, cleared.statusCode(), cleared.body());
        assertTrue(cleared.body().contains("\"hasHeaders\":false"));

        HttpResponse<String> unknown = client.get("/api/v1/mcp-servers/" + UUID.randomUUID());
        assertEquals(404, unknown.statusCode(), unknown.body());
        assertTrue(unknown.body().contains("MCP_SERVER_NOT_FOUND"));

        HttpResponse<String> deleted = client.write("DELETE", "/api/v1/mcp-servers/" + id, null);
        assertEquals(204, deleted.statusCode(), deleted.body());
        assertEquals(404, client.get("/api/v1/mcp-servers/" + id).statusCode());
    }

    @Test
    void aWriteWithoutTheCsrfTokenIsRefused() throws Exception {
        ConsoleClient client = console();
        assertEquals(200, client.signIn(LOGIN, PASSWORD).statusCode());

        HttpResponse<String> refused = client.postWithoutCsrf("/api/v1/mcp-servers", body("No token"));

        assertEquals(403, refused.statusCode(), refused.body());
    }

    private static String body(String name) {
        return "{\"name\":\"" + name + "\",\"description\":\"Read-only operational tools\","
                + "\"url\":\"https://mcp.example.com/mcp\",\"headers\":{\"Authorization\":\"Bearer "
                + SECRET + "\"},\"enabled\":true,\"requestTimeoutMillis\":30000}";
    }

    static final class ClusterHolder {

        static final ServiceCluster cluster;
        static final String edge;

        static {
            try {
                cluster = ServiceCluster.empty();
                cluster.reserve("identity-access", "aigc", "access-gateway");
                cluster.start(
                        "identity-access",
                        IdentityAccessApplication.class,
                        "--lightningpom.security.bootstrap-admin-login=" + LOGIN,
                        "--lightningpom.security.bootstrap-admin-password=" + PASSWORD);
                cluster.start("aigc", AiKnowledgeApplication.class);
                cluster.start("access-gateway", AccessGatewayApplication.class);
            } catch (Exception failure) {
                throw new IllegalStateException("the MCP server contract cluster did not start", failure);
            }
            edge = cluster.baseUrl("access-gateway");
            Runtime.getRuntime().addShutdownHook(new Thread(cluster::close, "mcp-server-contract-cluster-shutdown"));
        }
    }
}
