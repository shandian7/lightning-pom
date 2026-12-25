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
package com.lightningpom.ai.controlplane.mcp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.ai.controlplane.ai.ChatRunContext;
import com.lightningpom.ai.controlplane.mcp.client.McpClientProperties;
import com.lightningpom.ai.controlplane.mcp.client.McpNetworkGuard;
import com.lightningpom.ai.core.mcp.McpServerTool;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.mcp.McpServer;
import com.lightningpom.core.mcp.McpServerSecretCipher;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * The tool gateway: which tools the model is offered, and the recheck that stands between an approval
 * granted a minute ago and the call about to leave the building.
 */
class McpToolGatewayTest {

    private static final Instant AT = Instant.parse("2026-12-10T08:00:00Z");
    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final Principal OPERATOR = new Principal("operator-1", TENANT, Set.of(Role.OPERATOR));
    private static final Principal OBSERVER = new Principal("observer-1", TENANT, Set.of(Role.OBSERVER));

    @Test
    void onlyTheApprovedReadOnlyToolsReachTheModel() {
        Fixture fixture = new Fixture();
        McpServer server = fixture.server("Production ops", true);
        UUID approvedId = UUID.randomUUID();
        fixture.store.putTool(tool(
                server,
                approvedId,
                "list_incidents",
                "sha-1",
                McpServerTool.ReviewStatus.APPROVED,
                McpServerTool.RiskClass.READ_ONLY,
                "sha-1"));
        fixture.store.putTool(tool(
                server, UUID.randomUUID(), "get_incident", "sha-2", McpServerTool.ReviewStatus.PENDING, null, null));

        List<McpToolGateway.ApprovedMcpTool> approved = fixture.gateway.loadApproved(OPERATOR, List.of(server.id()));

        assertEquals(1, approved.size());
        assertEquals("list_incidents", approved.getFirst().remoteName());
        assertEquals("sha-1", approved.getFirst().definitionSha256());
        assertEquals(server.id(), approved.getFirst().serverId());
    }

    @Test
    void aDisabledServerIsNotOfferedAndAnObserverMayNotAsk() {
        Fixture fixture = new Fixture();
        McpServer server = fixture.server("Retired ops", false);
        UUID toolId = UUID.randomUUID();
        fixture.store.putTool(tool(
                server,
                toolId,
                "list_incidents",
                "sha-1",
                McpServerTool.ReviewStatus.APPROVED,
                McpServerTool.RiskClass.READ_ONLY,
                "sha-1"));

        assertThrows(
                IllegalArgumentException.class, () -> fixture.gateway.loadApproved(OPERATOR, List.of(server.id())));
        assertThrows(AuthorizationException.class, () -> fixture.gateway.loadApproved(OBSERVER, List.of(server.id())));
    }

    @Test
    void aToolTheModelDoesNotUnderstandIsRefusedBeforeItIsOffered() {
        Fixture fixture = new Fixture();
        McpServer server = fixture.server("Production ops", true);
        UUID toolId = UUID.randomUUID();
        fixture.store.putTool(new McpServerTool(
                TENANT,
                server.id(),
                toolId,
                "weird_tool",
                "A tool with a schema the model cannot read",
                "{\"type\":\"object\",\"properties\":{\"x\":{\"$ref\":\"#/nope\"}}}",
                "{\"name\":\"weird_tool\"}",
                "sha-9",
                "{}",
                true,
                McpServerTool.ReviewStatus.APPROVED,
                McpServerTool.RiskClass.READ_ONLY,
                "sha-9",
                "owner-1",
                AT,
                AT,
                AT,
                AT));

        assertThrows(
                IllegalArgumentException.class, () -> fixture.gateway.loadApproved(OPERATOR, List.of(server.id())));
    }

    @Test
    void anApprovalThatWentStaleIsRefusedAtTheMomentOfTheCall() {
        Fixture fixture = new Fixture();
        McpServer server = fixture.server("Production ops", true);
        UUID toolId = UUID.randomUUID();
        fixture.store.putTool(tool(
                server,
                toolId,
                "list_incidents",
                "sha-2",
                McpServerTool.ReviewStatus.APPROVED,
                McpServerTool.RiskClass.READ_ONLY,
                "sha-1"));

        McpToolGateway.ApprovedMcpTool approved = new McpToolGateway.ApprovedMcpTool(
                server.id(),
                server.name(),
                toolId,
                "list_incidents",
                "Reads incidents",
                java.util.Map.of("type", "object"),
                "sha-1");

        IllegalArgumentException failure = assertThrows(
                IllegalArgumentException.class,
                () -> fixture.gateway.execute(OPERATOR, approved, "{}", new ChatRunContext("run-1"), "call-1", 1));
        assertTrue(failure.getMessage().contains("no longer current"));
    }

    @Test
    void aToolThatDisappearedIsRefusedToo() {
        Fixture fixture = new Fixture();
        McpServer server = fixture.server("Production ops", true);

        McpToolGateway.ApprovedMcpTool approved = new McpToolGateway.ApprovedMcpTool(
                server.id(),
                server.name(),
                UUID.randomUUID(),
                "list_incidents",
                "Reads incidents",
                java.util.Map.of("type", "object"),
                "sha-1");

        IllegalArgumentException failure = assertThrows(
                IllegalArgumentException.class,
                () -> fixture.gateway.execute(OPERATOR, approved, "{}", new ChatRunContext("run-1"), "call-1", 1));
        assertTrue(failure.getMessage().contains("disappeared"));
    }

    private static McpServerTool tool(
            McpServer server,
            UUID id,
            String name,
            String sha,
            McpServerTool.ReviewStatus status,
            McpServerTool.RiskClass risk,
            String approvedSha) {
        return new McpServerTool(
                TENANT,
                server.id(),
                id,
                name,
                "Reads incidents",
                "{\"type\":\"object\",\"properties\":{}}",
                "{\"name\":\"" + name + "\"}",
                sha,
                "{}",
                true,
                status,
                risk,
                approvedSha,
                approvedSha == null ? null : "owner-1",
                approvedSha == null ? null : AT,
                AT,
                AT,
                AT);
    }

    /** The pieces the gateway needs, wired the way the application wires them. */
    private static final class Fixture {

        private final RecordingAuditRecorder recorder = new RecordingAuditRecorder();
        private final InMemoryMcpServerStore store = recorder.store;
        private final McpServerService servers;
        private final JdbcMcpToolGateway gateway;

        private Fixture() {
            Clock clock = Clock.fixed(AT, ZoneOffset.UTC);
            servers = new McpServerService(
                    store,
                    new McpServerSecretCipher() {
                        @Override
                        public SealedSecret seal(TenantId tenant, String serverId, String headerJson) {
                            return new SealedSecret("v1|" + tenant.value() + "|" + serverId + "|" + headerJson, 1);
                        }

                        @Override
                        public String open(TenantId tenant, String serverId, SealedSecret secret) {
                            return secret.ciphertext().split("\\|", 4)[3];
                        }
                    },
                    McpNetworkGuard.strict(),
                    new McpToolSchemaPolicy(),
                    recorder,
                    clock);
            McpClientMetrics metrics = new McpClientMetrics(new SimpleMeterRegistry());
            McpClientProvider provider = new McpClientProvider(properties(), servers, metrics, clock);
            gateway = new JdbcMcpToolGateway(
                    servers, store, provider, new McpToolSchemaPolicy(), metrics, recorder, clock);
        }

        private McpServer server(String name, boolean enabled) {
            McpServer server = servers.create(
                    new Principal("owner-1", TENANT, Set.of(Role.OWNER)),
                    new McpServerService.ServerDraft(name, null, "https://mcp.example.com/mcp", null, enabled, null));
            return server;
        }

        private static McpClientProperties properties() {
            return new McpClientProperties(
                    true,
                    Duration.ofSeconds(10),
                    Duration.ofSeconds(15),
                    Duration.ofSeconds(30),
                    Duration.ofSeconds(5),
                    Duration.ofMinutes(10),
                    Duration.ofSeconds(2),
                    20,
                    2 * 1024 * 1024,
                    200,
                    50,
                    65_536,
                    16_384,
                    32_000,
                    2_000,
                    8,
                    24,
                    8,
                    1_000,
                    20,
                    16_384,
                    65_536,
                    10_000,
                    100_000,
                    List.of(),
                    false,
                    false,
                    false);
        }
    }
}
