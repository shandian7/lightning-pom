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
import com.lightningpom.system.SystemConfigApplication;
import java.net.http.HttpResponse;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The AI chat entry point on the real cluster with an MCP server selected: the refusals that have to happen
 * before the event stream opens, because a refusal inside a committed 200 is a shape a browser cannot read.
 *
 * <p>Replaces the single-context suite: the session cookie is established at identity, the gateway forwards
 * the chat route, and aigc validates the request before opening the stream.
 */
@Tag("standalone-delivery")
class AiMcpChatClusterIT {

    private static final String LOGIN = "cluster-owner";
    private static final String PASSWORD = "cluster-secret-1";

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
        HttpResponse<String> refused = new ConsoleClient(ClusterHolder.edge)
                .post(
                        "/api/v1/ai/chat",
                        "{\"prompt\":\"list the incidents\",\"mcpServerIds\":[\"" + UUID.randomUUID() + "\"]}");

        assertEquals(401, refused.statusCode(), refused.body());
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
                        "--lightningpom.security.bootstrap-admin-login=" + LOGIN,
                        "--lightningpom.security.bootstrap-admin-password=" + PASSWORD);
                cluster.start("system-config", SystemConfigApplication.class);
                cluster.start("aigc", AiKnowledgeApplication.class);
                cluster.start("access-gateway", AccessGatewayApplication.class);
            } catch (Exception failure) {
                throw new IllegalStateException("the AI MCP chat contract cluster did not start", failure);
            }
            edge = cluster.baseUrl("access-gateway");
            Runtime.getRuntime().addShutdownHook(new Thread(cluster::close, "ai-mcp-chat-contract-cluster-shutdown"));
        }
    }
}
