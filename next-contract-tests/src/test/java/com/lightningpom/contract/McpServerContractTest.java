package com.lightningpom.contract;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.controlplane.ControlPlaneApplication;
import java.net.http.HttpResponse;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * The outbound MCP server management API over the real HTTP chain: the console session, the CSRF
 * handshake, the tenant-scoped CRUD, and the promise that a Header value never leaves the server.
 */
@SpringBootTest(classes = ControlPlaneApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Tag("standalone-delivery")
class McpServerContractTest {

    private static final String DATABASE = "target/mcp-server-contract-" + UUID.randomUUID() + ".db";
    private static final String LOGIN = "contract-owner";
    private static final String PASSWORD = "contract-secret-1";
    private static final String SECRET = "super-secret-token";

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + DATABASE);
        registry.add("lightningpom.security.bootstrap-admin-login", () -> LOGIN);
        registry.add("lightningpom.security.bootstrap-admin-password", () -> PASSWORD);
    }

    @LocalServerPort
    private int port;

    private ConsoleClient console() {
        return new ConsoleClient(port);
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
}
