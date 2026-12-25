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
import com.lightningpom.ai.core.kb.KbEmbedder;
import com.lightningpom.ai.core.kb.KbHashingEmbedder;
import com.lightningpom.contract.ConsoleClient;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.security.PlatformAdminStore;
import com.lightningpom.gateway.AccessGatewayApplication;
import com.lightningpom.identity.IdentityAccessApplication;
import com.lightningpom.system.SystemConfigApplication;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.core.annotation.Order;

/**
 * The chat entry point's knowledge-base half on the real cluster: dataset injection into the model
 * conversation, the built-in {@code kb_search} tool over a real tool round trip, and the refusals that have to
 * happen before the SSE response commits its 200.
 *
 * <p>Two environment fixtures make the suite hermetic. The embedder is the deterministic
 * {@link KbHashingEmbedder} (see {@link KbDatasetClusterIT}), so ingestion and retrieval never call an
 * external model. The chat model is a loopback stub speaking the streaming slice of OpenAI-compatible chat
 * completions: the first tool round asks for {@code kb_search}, the second answers with text. A request can
 * never name an endpoint, so the tenant catalogue row points at this stub.
 *
 * <p>The catalogue is written through {@code MANAGE_AI_PROVIDERS}/{@code MANAGE_TENANT_AI_MODELS}. A fresh
 * database has no platform administrator to grant those, and the bootstrap account is only a tenant OWNER,
 * so the identity context also runs the deployment's own "grant the account named by configuration" step for
 * the bootstrap login - the same act {@code lightningpom.platform-admin-user} performs in a real install.
 */
@Tag("standalone-delivery")
class AiKbChatClusterIT {

    private static final String LOGIN = "cluster-owner";
    private static final String PASSWORD = "cluster-secret-1";

    private static final List<String> modelRequests = new CopyOnWriteArrayList<>();

    private static HttpServer modelServer;
    private static int modelPort;
    private static String catalogModelId;
    private static UUID injectedDatasetId;

    @BeforeAll
    static void startModelStub() throws Exception {
        modelServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        modelServer.createContext("/v1/chat/completions", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            modelRequests.add(body);
            String data;
            if (body.contains("\"tool_choice\":\"auto\"")) {
                if (body.contains("\"role\":\"tool\"")) {
                    data = "{\"choices\":[{\"delta\":{\"content\":\"The knowledge base says restart the gateway.\"}}]}";
                } else {
                    // The model's whole decision, streamed as one OpenAI tool-call fragment.
                    String arguments = "{\"query\":\"incident runbook gateway-restart-procedure\"}";
                    String escaped = arguments.replace("\\", "\\\\").replace("\"", "\\\"");
                    data = "{\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"id\":\"call-kb-1\","
                            + "\"type\":\"function\",\"function\":{\"name\":\"kb_search\",\"arguments\":\""
                            + escaped + "\"}}]}}]}";
                }
            } else {
                data = "{\"choices\":[{\"delta\":{\"content\":\"plain answer\"}}]}";
            }
            byte[] bytes = ("data: " + data + "\n\n").getBytes(StandardCharsets.UTF_8);
            byte[] done = "data: [DONE]\n\n".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(200, bytes.length + done.length);
            try (var out = exchange.getResponseBody()) {
                out.write(bytes);
                out.write(done);
            }
            exchange.close();
        });
        modelServer.start();
        modelPort = modelServer.getAddress().getPort();
    }

    @AfterAll
    static void stopModelStub() {
        if (modelServer != null) {
            modelServer.stop(0);
        }
    }

    @TestConfiguration
    static class OfflineEmbedding {

        @Bean
        @Primary
        KbEmbedder hashingKbEmbedder() {
            return new KbHashingEmbedder();
        }
    }

    /**
     * Grants the bootstrap login the platform-administrator flag at startup, which is what lets the suite
     * create the catalogue provider and model the chat needs. It runs after every ordered bootstrap runner.
     */
    @TestConfiguration
    static class PlatformAdminFixture {

        @Bean
        @Order(org.springframework.core.Ordered.LOWEST_PRECEDENCE)
        ApplicationRunner contractPlatformAdmin(UserStore users, PlatformAdminStore admins, Clock clock) {
            return _ -> users.findByLogin(LOGIN).ifPresent(account -> {
                admins.grant(account.id(), "contract-test", clock.instant());
                admins.bumpPermissionVersion(account.id());
            });
        }
    }

    @Test
    void datasetInjectionEmitsATraceThenSourcesAndAnInjectedSystemMessage() throws Exception {
        ConsoleClient client = signIn();
        provisionModel(client);
        ensureInjectedDocument(client);

        HttpResponse<String> stream = client.post(
                "/api/v1/ai/chat",
                "{\"prompt\":\"what is the incident runbook gateway-restart-procedure?\",\"datasetIds\":[\""
                        + injectedDatasetId + "\"]}");
        assertEquals(200, stream.statusCode(), stream.body());
        String body = stream.body();

        assertTrue(body.contains("event:kb_trace"), body);
        assertTrue(body.contains("event:kb_sources"), body);
        assertTrue(body.indexOf("event:kb_trace") < body.indexOf("event:kb_sources"), body);
        assertTrue(body.contains("\"stage\":\"INJECT\""), body);
        assertTrue(body.contains("\"status\":\"OK\""), body);
        // kb_sources carries the hit's identity - title and heading - not its body text.
        assertTrue(body.contains("Incident runbook"), body);
        assertTrue(body.contains("event:done"), body);

        // The trace and sources are only half the promise: the fragments have to reach the model as a system
        // message placed ahead of the user's own words.
        String sent = modelRequests.get(modelRequests.size() - 1);
        assertTrue(sent.contains("知识片段"), sent);
        assertTrue(sent.contains("\"role\":\"system\""), sent);
        assertTrue(sent.contains("gateway-restart-procedure"), sent);
    }

    @Test
    void kbSearchTrueLetsTheModelCallTheKnowledgeBaseTool() throws Exception {
        ConsoleClient client = signIn();
        provisionModel(client);
        ensureInjectedDocument(client);

        HttpResponse<String> stream = client.post(
                "/api/v1/ai/chat",
                "{\"prompt\":\"search the knowledge base\",\"kbSearch\":true,\"datasetIds\":[\"" + injectedDatasetId
                        + "\"]}");
        assertEquals(200, stream.statusCode(), stream.body());
        String body = stream.body();

        assertTrue(body.contains("event:run_started"), body);
        assertTrue(body.contains("event:tool_start"), body);
        assertTrue(body.contains("event:tool_result"), body);
        assertTrue(body.indexOf("event:tool_start") < body.indexOf("event:tool_result"), body);
        assertTrue(body.contains("\"serverName\":\"Knowledge base\""), body);
        assertTrue(body.contains("\"toolName\":\"kb_search\""), body);
        assertTrue(body.contains("\"status\":\"OK\""), body);
        assertTrue(body.contains("event:done"), body);
    }

    @Test
    void aStructuredAnswerCannotBeCombinedWithKbSearch() throws Exception {
        ConsoleClient client = signIn();

        HttpResponse<String> refused = client.post(
                "/api/v1/ai/chat", "{\"prompt\":\"summarize the incidents\",\"structured\":true,\"kbSearch\":true}");

        assertEquals(400, refused.statusCode(), refused.body());
        assertTrue(refused.body().contains("STRUCTURED_WITH_TOOLS_UNSUPPORTED"), refused.body());
        assertFalse(refused.body().contains("text/event-stream"));
    }

    @Test
    void aRemoteMcpServerAndKbSearchPassRequestValidation() throws Exception {
        ConsoleClient client = signIn();
        provisionModel(client);
        ensureInjectedDocument(client);

        // The pair is not a combination refusal: the request reaches MCP tool loading and stops there,
        // because this contract database has an MCP server row but no approved tools behind it.
        HttpResponse<String> server = client.post(
                "/api/v1/mcp-servers",
                "{\"name\":\"Contract ops\",\"description\":\"Read-only operational tools\","
                        + "\"url\":\"https://mcp.example.com/mcp\",\"headers\":{},\"enabled\":true,"
                        + "\"requestTimeoutMillis\":30000}");
        assertEquals(201, server.statusCode(), server.body());
        String mcpServerId = ConsoleClient.field(server.body(), "id");

        HttpResponse<String> chat = client.post(
                "/api/v1/ai/chat",
                "{\"prompt\":\"search the knowledge base\",\"kbSearch\":true,\"datasetIds\":[\"" + injectedDatasetId
                        + "\"],\"mcpServerIds\":[\"" + mcpServerId + "\"]}");

        assertEquals(409, chat.statusCode(), chat.body());
        assertTrue(chat.body().contains("NO_APPROVED_MCP_TOOLS"), chat.body());
        assertFalse(chat.body().contains("STRUCTURED_WITH_TOOLS_UNSUPPORTED"), chat.body());
    }

    @Test
    void aCallerWithoutTheKbSearchActionIsRefusedBeforeTheStreamOpens() throws Exception {
        ConsoleClient reader = restrictedReader();

        HttpResponse<String> refused = reader.post(
                "/api/v1/ai/chat",
                "{\"prompt\":\"what is the incident runbook?\",\"datasetIds\":[\"" + UUID.randomUUID() + "\"]}");

        assertEquals(403, refused.statusCode(), refused.body());
        assertTrue(refused.body().contains("FORBIDDEN"), refused.body());
        assertFalse(refused.body().contains("text/event-stream"));
    }

    private synchronized void provisionModel(ConsoleClient admin) throws Exception {
        if (catalogModelId != null) {
            return;
        }
        HttpResponse<String> provider = admin.post(
                "/api/v1/ai/providers",
                "{\"providerCode\":\"stub-" + UUID.randomUUID().toString().substring(0, 8)
                        + "\",\"name\":\"Stub model\",\"baseUrl\":\"http://127.0.0.1:" + modelPort
                        + "/v1\",\"capabilities\":[\"CHAT\"],\"enabled\":true}");
        assertEquals(201, provider.statusCode(), provider.body());
        String providerId = ConsoleClient.field(provider.body(), "id");

        HttpResponse<String> credential =
                admin.write("PUT", "/api/v1/ai/providers/" + providerId + "/credential", "{\"apiKey\":\"stub-key\"}");
        assertEquals(204, credential.statusCode(), credential.body());

        HttpResponse<String> model = admin.post(
                "/api/v1/ai/models",
                "{\"providerId\":\"" + providerId + "\",\"modelType\":\"CHAT\",\"modelName\":\"stub-chat\","
                        + "\"displayName\":\"Stub chat\",\"extData\":{\"toolCalling\":true},\"enabled\":true}");
        assertEquals(201, model.statusCode(), model.body());
        catalogModelId = ConsoleClient.field(model.body(), "id");

        HttpResponse<String> preference = admin.write(
                "PUT", "/api/v1/ai/models/" + catalogModelId + "/preference", "{\"enabled\":true,\"isDefault\":true}");
        assertEquals(200, preference.statusCode(), preference.body());
    }

    private synchronized void ensureInjectedDocument(ConsoleClient admin) throws Exception {
        if (injectedDatasetId != null) {
            return;
        }
        HttpResponse<String> dataset = admin.post(
                "/api/v1/kb/datasets",
                "{\"name\":\"RAG contract dataset\",\"description\":\"contract\",\"topK\":5,\"scoreThreshold\":0.05}");
        assertEquals(201, dataset.statusCode(), dataset.body());
        injectedDatasetId = UUID.fromString(ConsoleClient.field(dataset.body(), "id"));

        HttpResponse<String> document = admin.post(
                "/api/v1/kb/documents",
                "{\"datasetId\":\"" + injectedDatasetId + "\",\"title\":\"Incident runbook\","
                        + "\"sourceType\":\"MANUAL\",\"sourceRef\":\"contract\",\"content\":\"Incident runbook: "
                        + "execute the gateway-restart-procedure when the pager fires.\"}");
        assertEquals(201, document.statusCode(), document.body());
    }

    /** See {@link KbDatasetClusterIT}: a custom role is the only way to lack {@code USE_KB_SEARCH}. */
    private ConsoleClient restrictedReader() throws Exception {
        ConsoleClient admin = signIn();
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        HttpResponse<String> role = admin.post(
                "/api/v1/roles",
                "{\"slug\":\"chat-only-" + suffix + "\",\"nameKey\":\"Chat only\",\"actions\":[\"USE_AI_CHAT\"],"
                        + "\"menus\":[],\"scopes\":[]}");
        assertEquals(201, role.statusCode(), role.body());
        String roleId = ConsoleClient.field(role.body(), "id");

        String login = "chat-only-" + suffix;
        HttpResponse<String> created = admin.post(
                "/api/v1/users",
                "{\"loginName\":\"" + login + "\",\"displayName\":\"Chat only\","
                        + "\"password\":\"member-initial-1\",\"roles\":[\"OBSERVER\"]}");
        assertEquals(201, created.statusCode(), created.body());
        String userId = ConsoleClient.field(created.body(), "id");

        HttpResponse<String> assigned =
                admin.write("PUT", "/api/v1/members/" + userId + "/roles", "{\"roles\":[\"" + roleId + "\"]}");
        assertEquals(204, assigned.statusCode(), assigned.body());

        ConsoleClient member = new ConsoleClient(ClusterHolder.edge);
        assertEquals(200, member.signIn(login, "member-initial-1").statusCode());
        HttpResponse<String> rotated = member.write(
                "POST",
                "/api/v1/session/password",
                "{\"current\":\"member-initial-1\",\"newPassword\":\"member-secret-12\"}");
        assertEquals(204, rotated.statusCode(), rotated.body());
        return member;
    }

    private ConsoleClient signIn() throws Exception {
        ConsoleClient client = new ConsoleClient(ClusterHolder.edge);
        assertEquals(200, client.signIn(LOGIN, PASSWORD).statusCode());
        return client;
    }

    static final class ClusterHolder {

        static final ServiceCluster cluster;
        static final String edge;

        static {
            try {
                cluster = ServiceCluster.empty();
                cluster.reserve("identity-access", "system-config", "aigc", "access-gateway");
                cluster.start(
                        "identity-access",
                        IdentityAccessApplication.class,
                        new Class<?>[] {PlatformAdminFixture.class},
                        "--lightningpom.security.bootstrap-admin-login=" + LOGIN,
                        "--lightningpom.security.bootstrap-admin-password=" + PASSWORD);
                cluster.start("system-config", SystemConfigApplication.class);
                cluster.start("aigc", AiKnowledgeApplication.class, new Class<?>[] {OfflineEmbedding.class});
                cluster.start("access-gateway", AccessGatewayApplication.class);
            } catch (Exception failure) {
                throw new IllegalStateException("the AI KB chat contract cluster did not start", failure);
            }
            edge = cluster.baseUrl("access-gateway");
            Runtime.getRuntime().addShutdownHook(new Thread(cluster::close, "ai-kb-chat-contract-cluster-shutdown"));
        }
    }
}
