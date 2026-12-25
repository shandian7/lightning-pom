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
package com.lightningpom.ai.controlplane.mcp.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.ai.controlplane.mcp.InMemoryMcpServerStore;
import com.lightningpom.ai.controlplane.mcp.McpClientMetrics;
import com.lightningpom.ai.controlplane.mcp.McpClientProvider;
import com.lightningpom.ai.controlplane.mcp.McpServerService;
import com.lightningpom.ai.controlplane.mcp.McpToolCatalogService;
import com.lightningpom.ai.controlplane.mcp.McpToolSchemaPolicy;
import com.lightningpom.ai.controlplane.mcp.RecordingAuditRecorder;
import com.lightningpom.ai.core.mcp.McpServerStore;
import com.lightningpom.ai.core.mcp.McpServerTool;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.mcp.McpServer;
import com.lightningpom.core.mcp.McpServerSecretCipher;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Discovery against a loopback MCP fixture: what a sync stores, what a changed definition does to the
 * review, and what the connection test reports.
 */
class McpToolCatalogServiceTest {

    private static final Instant AT = Instant.parse("2026-12-10T08:00:00Z");
    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final Principal OWNER = new Principal("owner-1", TENANT, Set.of(Role.OWNER));

    @Test
    void aSyncStoresTheDiscoveredToolsAsPendingAndUnreviewed() throws Exception {
        try (McpTestServer fixture = new McpTestServer()) {
            fixture.fallback = (exchange, request) -> {
                if ("tools/list".equals(request.path("method").asString())) {
                    fixture.send(
                            exchange,
                            McpTestServer.Reply.json(
                                    request, Map.of("tools", List.of(tool("list_incidents", "Reads incidents")))));
                } else {
                    fixture.send(exchange, McpTestServer.Reply.json(request, Map.of()));
                }
            };
            Fixture wiring = new Fixture(fixture.url());

            McpToolCatalogService.ConnectionTest test = wiring.catalog.test(OWNER, wiring.server.id());
            assertTrue(test.ok());
            assertEquals(1, test.toolCount());
            assertEquals("2025-11-25", test.protocolVersion());

            McpServerStore.SyncCounts counts = wiring.catalog.sync(OWNER, wiring.server.id());
            assertEquals(1, counts.added());
            assertEquals(0, counts.changed());
            assertEquals(0, counts.missing());
            assertEquals(1, counts.total());

            McpServerTool stored =
                    wiring.store.listTools(TENANT, wiring.server.id(), false).getFirst();
            assertEquals("list_incidents", stored.name());
            assertEquals("Reads incidents", stored.description());
            assertEquals(McpServerTool.ReviewStatus.PENDING, stored.reviewStatus());
            assertTrue(stored.present());
            assertEquals(
                    McpToolCatalogService.sha256Canonical(Map.of(
                            "name",
                            "list_incidents",
                            "description",
                            "Reads incidents",
                            "inputSchema",
                            Map.of("type", "object", "properties", Map.of()),
                            "annotations",
                            Map.of("readOnlyHint", true))),
                    stored.definitionSha256());
        }
    }

    @Test
    void theDigestIgnoresTheOrderOfTheKeys() {
        String first = McpToolCatalogService.sha256Canonical(Map.of("b", 2, "a", 1));
        String second = McpToolCatalogService.sha256Canonical(Map.of("a", 1, "b", 2));

        assertEquals(first, second);
        assertFalse(first.equals(McpToolCatalogService.sha256Canonical(Map.of("a", 1, "b", 3))));
    }

    @Test
    void aServerThatCannotBeReachedIsReportedRatherThanThrown() throws Exception {
        try (McpTestServer fixture = new McpTestServer()) {
            fixture.fallback = (exchange, request) -> {
                if ("tools/list".equals(request.path("method").asString())) {
                    fixture.send(
                            exchange,
                            McpTestServer.Reply.json(
                                    request, Map.of("tools", List.of(tool("list_incidents", "Reads incidents")))));
                } else {
                    fixture.send(exchange, McpTestServer.Reply.json(request, Map.of()));
                }
            };
            Fixture wiring = new Fixture(fixture.url());
            fixture.close();

            McpToolCatalogService.ConnectionTest test = wiring.catalog.test(OWNER, wiring.server.id());

            assertFalse(test.ok());
            assertEquals("UNAVAILABLE", test.category());
            assertEquals("the MCP server connection failed", test.message());
        }
    }

    private static Map<String, Object> tool(String name, String description) {
        return Map.of(
                "name",
                name,
                "description",
                description,
                "inputSchema",
                Map.of("type", "object", "properties", Map.of()),
                "annotations",
                Map.of("readOnlyHint", true));
    }

    /** The service, the provider and the catalogue, wired the way the application wires them. */
    private static final class Fixture {

        private final RecordingAuditRecorder recorder = new RecordingAuditRecorder();
        private final InMemoryMcpServerStore store = recorder.store;
        private final McpServerService servers;
        private final McpToolCatalogService catalog;
        private final McpServer server;

        private Fixture(String url) {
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
                    new McpNetworkGuard(new AddressPolicy(Set.of(), true, true, true)),
                    new McpToolSchemaPolicy(),
                    recorder,
                    clock);
            McpClientMetrics metrics = new McpClientMetrics(new SimpleMeterRegistry());
            McpClientProvider provider = new McpClientProvider(properties(), servers, metrics, clock);
            catalog = new McpToolCatalogService(servers, store, provider, metrics, recorder, clock);
            server = servers.create(OWNER, new McpServerService.ServerDraft("Fixture", null, url, null, true, 30_000));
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
                    true,
                    true,
                    true);
        }
    }
}
