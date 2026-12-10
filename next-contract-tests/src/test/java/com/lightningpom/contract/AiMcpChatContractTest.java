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
 * The AI chat entry point with an MCP server selected: the refusals that have to happen before the
 * event stream opens, because a refusal inside a committed 200 is a shape a browser cannot read.
 */
@SpringBootTest(classes = ControlPlaneApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Tag("standalone-delivery")
class AiMcpChatContractTest {

    private static final String DATABASE = "target/ai-mcp-contract-" + UUID.randomUUID() + ".db";
    private static final String LOGIN = "contract-owner";
    private static final String PASSWORD = "contract-secret-1";

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + DATABASE);
        registry.add("lightningpom.security.bootstrap-admin-login", () -> LOGIN);
        registry.add("lightningpom.security.bootstrap-admin-password", () -> PASSWORD);
    }

    @LocalServerPort
    private int port;

    @Test
    void aStructuredAnswerCannotBeCombinedWithMcpTools() throws Exception {
        ConsoleClient client = signIn();

        HttpResponse<String> refused = client.post(
                "/api/v1/ai/chat",
                "{\"prompt\":\"list the incidents\",\"structured\":true,\"mcpServerIds\":[\"" + UUID.randomUUID()
                        + "\"]}");

        assertEquals(400, refused.statusCode(), refused.body());
        assertTrue(refused.body().contains("STRUCTURED_WITH_TOOLS_UNSUPPORTED"));
        assertFalse(refused.body().contains("text/event-stream"));
    }

    @Test
    void oneServerPerChatIsTheRuleInP0() throws Exception {
        ConsoleClient client = signIn();

        HttpResponse<String> refused = client.post(
                "/api/v1/ai/chat",
                "{\"prompt\":\"list the incidents\",\"mcpServerIds\":[\"" + UUID.randomUUID() + "\",\""
                        + UUID.randomUUID() + "\"]}");

        assertEquals(400, refused.statusCode(), refused.body());
        assertTrue(refused.body().contains("MCP_SERVER_LIMIT"));
    }

    @Test
    void aModelThatIsNotMarkedForToolCallingIsRefusedBeforeTheStreamOpens() throws Exception {
        ConsoleClient client = signIn();

        HttpResponse<String> refused = client.post(
                "/api/v1/ai/chat",
                "{\"prompt\":\"list the incidents\",\"mcpServerIds\":[\"" + UUID.randomUUID() + "\"]}");

        assertEquals(400, refused.statusCode(), refused.body());
        assertTrue(refused.body().contains("MODEL_TOOLS_UNSUPPORTED"));
    }

    @Test
    void theChatEntryPointRefusesAnAnonymousCaller() throws Exception {
        HttpResponse<String> refused = new ConsoleClient(port)
                .post(
                        "/api/v1/ai/chat",
                        "{\"prompt\":\"list the incidents\",\"mcpServerIds\":[\"" + UUID.randomUUID() + "\"]}");

        assertEquals(401, refused.statusCode(), refused.body());
    }

    private ConsoleClient signIn() throws Exception {
        ConsoleClient client = new ConsoleClient(port);
        assertEquals(200, client.signIn(LOGIN, PASSWORD).statusCode());
        return client;
    }
}
