package com.lightningpom.contract;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.controlplane.ControlPlaneApplication;
import com.lightningpom.controlplane.mcp.McpClientService;
import com.lightningpom.controlplane.mcp.McpSessionStore;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * The MCP endpoint over the real HTTP chain: token admission, JSON-RPC, the session header, the SSE response
 * shape and a controlled write's two-step confirmation. The registry unit tests cover each tool in isolation;
 * this suite covers the door and transport they sit behind.
 */
@SpringBootTest(classes = ControlPlaneApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Tag("standalone-delivery")
class McpEndpointContractTest {

    private static final String DATABASE = "target/mcp-contract-" + UUID.randomUUID() + ".db";

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + DATABASE);
    }

    @LocalServerPort
    private int port;

    @Autowired
    private McpClientService clients;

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
        assertEquals(200, call.statusCode());
        assertTrue(call.body().contains("\"isError\":false"));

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

    private String register(Role role) {
        String clientId = "mcp-" + UUID.randomUUID().toString().substring(0, 8);
        Principal owner = new Principal(UUID.randomUUID().toString(), TenantId.STANDALONE, Set.of(Role.OWNER));
        return clients.register(owner, "contract " + clientId, clientId, role).token();
    }

    private static String json(String method, int id, String params) {
        return "{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"method\":\"" + method + "\""
                + (params == null ? "" : ",\"params\":" + params) + "}";
    }

    private HttpResponse<String> post(String token, String session, String body, String accept) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1/mcp"))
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
}
