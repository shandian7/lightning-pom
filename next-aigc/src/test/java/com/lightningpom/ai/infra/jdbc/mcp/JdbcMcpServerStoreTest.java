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
package com.lightningpom.ai.infra.jdbc.mcp;

import static com.lightningpom.ai.core.mcp.McpServerStore.DiscoveredTool;
import static com.lightningpom.ai.core.mcp.McpServerStore.SyncCounts;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.ai.core.mcp.McpServerTool;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.mcp.McpServer;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.platform.infra.jdbc.SqliteFixture;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The outbound MCP server row and its reviewed tool catalogue: the round trip, the filters, the review
 * state machine and the tenant boundary.
 */
class JdbcMcpServerStoreTest {

    private static final Instant AT = Instant.parse("2026-12-10T08:00:00Z");
    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final TenantId OTHER = new TenantId(UUID.fromString("11111111-2222-3333-4444-555555555555"));

    @Test
    void aServerRoundTripsWithItsHeaderSecretAndStaysInsideItsTenant(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("mcp-servers.db"))) {
            JdbcMcpServerStore store = store(fixture);
            McpServer server = server(TENANT, "Production ops", true);
            store.createServer(server);

            McpServer found = store.findServer(TENANT, server.id()).orElseThrow();
            assertEquals("Production ops", found.name());
            assertEquals("Read-only operational tools", found.description());
            assertEquals("STREAMABLE", found.transport());
            assertEquals("https://mcp.example.com/mcp", found.url());
            assertEquals("v1:sealed", found.headersSecret().ciphertext());
            assertEquals(1, found.headersKeyVersion());
            assertTrue(found.enabled());
            assertEquals(30_000, found.requestTimeoutMillis());
            assertEquals("owner", found.createdBy());

            McpServer renamed = new McpServer(
                    TENANT,
                    server.id(),
                    "Production ops v2",
                    "Still read-only",
                    "STREAMABLE",
                    "https://mcp.example.com/mcp",
                    new SealedSecret("v2:sealed", 2),
                    2,
                    false,
                    45_000,
                    "owner",
                    AT,
                    "operator",
                    AT.plusSeconds(60));
            assertTrue(store.updateServer(renamed));
            McpServer updated = store.findServer(TENANT, server.id()).orElseThrow();
            assertEquals("Production ops v2", updated.name());
            assertFalse(updated.enabled());
            assertEquals(45_000, updated.requestTimeoutMillis());
            assertEquals("v2:sealed", updated.headersSecret().ciphertext());
            assertEquals(2, updated.headersKeyVersion());

            assertTrue(store.findServer(OTHER, server.id()).isEmpty());
            assertFalse(store.updateServer(withTenant(renamed, OTHER)));
            assertFalse(store.deleteServer(OTHER, server.id()));
            assertTrue(store.deleteServer(TENANT, server.id()));
            assertTrue(store.findServer(TENANT, server.id()).isEmpty());
            assertFalse(store.deleteServer(TENANT, server.id()));
        }
    }

    @Test
    void aServerWithoutHeadersKeepsBothSecretColumnsEmpty(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("mcp-servers.db"))) {
            JdbcMcpServerStore store = store(fixture);
            McpServer server = new McpServer(
                    TENANT,
                    UUID.randomUUID(),
                    "No headers",
                    null,
                    "STREAMABLE",
                    "https://mcp.example.com/mcp",
                    null,
                    null,
                    true,
                    30_000,
                    "owner",
                    AT,
                    "owner",
                    AT);
            store.createServer(server);

            McpServer found = store.findServer(TENANT, server.id()).orElseThrow();
            assertNull(found.headersSecret());
            assertNull(found.headersKeyVersion());
            assertNull(found.description());
        }
    }

    @Test
    void theServerPageFiltersByNameAndByTheEnabledFlag(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("mcp-servers.db"))) {
            JdbcMcpServerStore store = store(fixture);
            store.createServer(server(TENANT, "Production ops", true));
            store.createServer(server(TENANT, "Staging ops", true));
            store.createServer(server(TENANT, "Retired ops", false));

            PageResult<McpServer> all = store.pageServers(TENANT, PageRequest.of(1, 10), null, null);
            assertEquals(3, all.total());
            assertEquals(3, all.records().size());
            assertEquals(1, all.pages());

            PageResult<McpServer> named = store.pageServers(TENANT, PageRequest.of(1, 10), "PRODUCTION", null);
            assertEquals(1, named.total());
            assertEquals("Production ops", named.records().getFirst().name());

            PageResult<McpServer> disabled = store.pageServers(TENANT, PageRequest.of(1, 10), null, false);
            assertEquals(1, disabled.total());
            assertEquals("Retired ops", disabled.records().getFirst().name());

            PageResult<McpServer> enabled = store.pageServers(TENANT, PageRequest.of(1, 10), null, true);
            assertEquals(2, enabled.total());

            assertEquals(
                    0,
                    store.pageServers(OTHER, PageRequest.of(1, 10), null, null).total());

            PageResult<McpServer> paged = store.pageServers(TENANT, PageRequest.of(1, 2), null, null);
            assertEquals(3, paged.total());
            assertEquals(2, paged.records().size());
            assertEquals(2, paged.pages());
        }
    }

    @Test
    void discoveryAddsToolsAndKeepsTheReviewStateWhileTheDefinitionIsUnchanged(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("mcp-servers.db"))) {
            JdbcMcpServerStore store = store(fixture);
            UUID serverId = UUID.randomUUID();
            store.createServer(serverWithId(TENANT, serverId, "Production ops", true));

            SyncCounts first = store.replaceDiscoveredTools(
                    TENANT,
                    serverId,
                    List.of(discovered("list_incidents", "sha-1"), discovered("get_incident", "sha-2")),
                    AT);
            assertEquals(2, first.added());
            assertEquals(0, first.changed());
            assertEquals(0, first.missing());
            assertEquals(2, first.total());

            List<McpServerTool> pending = store.listTools(TENANT, serverId, false);
            assertEquals(2, pending.size());
            assertEquals("get_incident", pending.getFirst().name());
            assertEquals(McpServerTool.ReviewStatus.PENDING, pending.getFirst().reviewStatus());
            assertNull(pending.getFirst().riskClass());
            assertTrue(pending.getFirst().present());

            McpServerTool listed = pending.getFirst();
            assertTrue(store.reviewTool(
                    TENANT,
                    serverId,
                    listed.id(),
                    McpServerTool.ReviewStatus.APPROVED,
                    McpServerTool.RiskClass.READ_ONLY,
                    listed.definitionSha256(),
                    "owner",
                    AT.plusSeconds(30),
                    AT.plusSeconds(30)));
            assertEquals(1, store.listTools(TENANT, serverId, true).size());

            SyncCounts again = store.replaceDiscoveredTools(
                    TENANT,
                    serverId,
                    List.of(discovered("list_incidents", "sha-1"), discovered("get_incident", "sha-2")),
                    AT.plusSeconds(60));
            assertEquals(0, again.added());
            assertEquals(0, again.changed());
            assertEquals(0, again.missing());

            McpServerTool stillApproved =
                    store.findTool(TENANT, serverId, listed.id()).orElseThrow();
            assertEquals(McpServerTool.ReviewStatus.APPROVED, stillApproved.reviewStatus());
            assertEquals(McpServerTool.RiskClass.READ_ONLY, stillApproved.riskClass());
            assertEquals("owner", stillApproved.approvedBy());
            assertTrue(stillApproved.approvedAndCurrent());
            assertEquals(AT.plusSeconds(60), stillApproved.lastSeenAt());
        }
    }

    @Test
    void aChangedDefinitionPutsTheToolBackToPendingAndAMissingToolGoesAbsent(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("mcp-servers.db"))) {
            JdbcMcpServerStore store = store(fixture);
            UUID serverId = UUID.randomUUID();
            store.createServer(serverWithId(TENANT, serverId, "Production ops", true));
            store.replaceDiscoveredTools(
                    TENANT,
                    serverId,
                    List.of(discovered("list_incidents", "sha-1"), discovered("get_incident", "sha-2")),
                    AT);

            McpServerTool listed = byName(store.listTools(TENANT, serverId, false), "list_incidents");
            McpServerTool alsoListed = byName(store.listTools(TENANT, serverId, false), "get_incident");
            for (McpServerTool candidate : List.of(listed, alsoListed)) {
                store.reviewTool(
                        TENANT,
                        serverId,
                        candidate.id(),
                        McpServerTool.ReviewStatus.APPROVED,
                        McpServerTool.RiskClass.READ_ONLY,
                        candidate.definitionSha256(),
                        "owner",
                        AT,
                        AT);
            }

            SyncCounts changed = store.replaceDiscoveredTools(
                    TENANT, serverId, List.of(discovered("list_incidents", "sha-3")), AT.plusSeconds(60));
            assertEquals(0, changed.added());
            assertEquals(1, changed.changed());
            assertEquals(1, changed.missing());
            assertEquals(1, changed.total());

            McpServerTool reset = store.findTool(TENANT, serverId, listed.id()).orElseThrow();
            assertEquals(McpServerTool.ReviewStatus.PENDING, reset.reviewStatus());
            assertNull(reset.riskClass());
            assertNull(reset.approvedDefinitionSha256());
            assertNull(reset.approvedBy());
            assertFalse(reset.approvedAndCurrent());
            assertTrue(reset.present());
            assertEquals("sha-3", reset.definitionSha256());

            // A tool that stopped being offered keeps its review record but can no longer be called.
            McpServerTool absent = byName(store.listTools(TENANT, serverId, false), "get_incident");
            assertFalse(absent.present());
            assertFalse(absent.approvedAndCurrent());
            assertEquals(McpServerTool.ReviewStatus.APPROVED, absent.reviewStatus());
            assertEquals("sha-2", absent.definitionSha256());
        }
    }

    @Test
    void aDuplicateRemoteToolNameIsRefused(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("mcp-servers.db"))) {
            JdbcMcpServerStore store = store(fixture);
            UUID serverId = UUID.randomUUID();
            assertThrows(
                    IllegalArgumentException.class,
                    () -> store.replaceDiscoveredTools(
                            TENANT,
                            serverId,
                            List.of(discovered("list_incidents", "sha-1"), discovered("list_incidents", "sha-2")),
                            AT));
        }
    }

    @Test
    void theToolPageFiltersByReviewStatusAndPresence(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("mcp-servers.db"))) {
            JdbcMcpServerStore store = store(fixture);
            UUID serverId = UUID.randomUUID();
            store.createServer(serverWithId(TENANT, serverId, "Production ops", true));
            store.replaceDiscoveredTools(
                    TENANT,
                    serverId,
                    List.of(discovered("list_incidents", "sha-1"), discovered("get_incident", "sha-2")),
                    AT);

            McpServerTool listed = store.listTools(TENANT, serverId, false).getFirst();
            store.reviewTool(
                    TENANT,
                    serverId,
                    listed.id(),
                    McpServerTool.ReviewStatus.APPROVED,
                    McpServerTool.RiskClass.READ_ONLY,
                    listed.definitionSha256(),
                    "owner",
                    AT,
                    AT);

            PageResult<McpServerTool> approved =
                    store.pageTools(TENANT, serverId, PageRequest.of(1, 10), McpServerTool.ReviewStatus.APPROVED, null);
            assertEquals(1, approved.total());
            assertEquals(1, approved.records().size());

            PageResult<McpServerTool> pending =
                    store.pageTools(TENANT, serverId, PageRequest.of(1, 10), McpServerTool.ReviewStatus.PENDING, null);
            assertEquals(1, pending.total());

            PageResult<McpServerTool> present = store.pageTools(TENANT, serverId, PageRequest.of(1, 10), null, true);
            assertEquals(2, present.total());

            PageResult<McpServerTool> absent = store.pageTools(TENANT, serverId, PageRequest.of(1, 10), null, false);
            assertEquals(0, absent.total());

            assertEquals(
                    0,
                    store.pageTools(OTHER, serverId, PageRequest.of(1, 10), null, null)
                            .total());
            assertTrue(store.findTool(OTHER, serverId, listed.id()).isEmpty());
        }
    }

    @Test
    void onlyAnEnabledServerWithAnApprovedCurrentReadOnlyToolIsSelectable(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("mcp-servers.db"))) {
            JdbcMcpServerStore store = store(fixture);
            McpServer enabled = server(TENANT, "Production ops", true);
            McpServer disabled = server(TENANT, "Retired ops", false);
            store.createServer(enabled);
            store.createServer(disabled);

            UUID serverId = enabled.id();
            store.replaceDiscoveredTools(TENANT, serverId, List.of(discovered("list_incidents", "sha-1")), AT);
            assertTrue(store.listSelectable(TENANT).isEmpty());

            McpServerTool listed = store.listTools(TENANT, serverId, false).getFirst();
            store.reviewTool(
                    TENANT,
                    serverId,
                    listed.id(),
                    McpServerTool.ReviewStatus.APPROVED,
                    McpServerTool.RiskClass.READ_ONLY,
                    "a-different-hash",
                    "owner",
                    AT,
                    AT);
            assertTrue(store.listSelectable(TENANT).isEmpty());

            store.reviewTool(
                    TENANT,
                    serverId,
                    listed.id(),
                    McpServerTool.ReviewStatus.APPROVED,
                    McpServerTool.RiskClass.READ_ONLY,
                    listed.definitionSha256(),
                    "owner",
                    AT,
                    AT);
            List<McpServer> selectable = store.listSelectable(TENANT);
            assertEquals(1, selectable.size());
            assertEquals("Production ops", selectable.getFirst().name());

            assertTrue(store.listSelectable(OTHER).isEmpty());
        }
    }

    private static McpServerTool byName(List<McpServerTool> tools, String name) {
        return tools.stream()
                .filter(tool -> tool.name().equals(name))
                .findFirst()
                .orElseThrow();
    }

    private static JdbcMcpServerStore store(SqliteFixture fixture) {
        return new JdbcMcpServerStore(
                fixture.jdbc(), new TransactionTemplate(new DataSourceTransactionManager(fixture.dataSource())));
    }

    private static McpServer server(TenantId tenant, String name, boolean enabled) {
        return new McpServer(
                tenant,
                UUID.randomUUID(),
                name,
                "Read-only operational tools",
                McpServer.STREAMABLE,
                "https://mcp.example.com/mcp",
                new SealedSecret("v1:sealed", 1),
                1,
                enabled,
                30_000,
                "owner",
                AT,
                "owner",
                AT);
    }

    private static McpServer serverWithId(TenantId tenant, UUID id, String name, boolean enabled) {
        McpServer server = server(tenant, name, enabled);
        return new McpServer(
                tenant,
                id,
                server.name(),
                server.description(),
                server.transport(),
                server.url(),
                server.headersSecret(),
                server.headersKeyVersion(),
                server.enabled(),
                server.requestTimeoutMillis(),
                server.createdBy(),
                server.createdAt(),
                server.updatedBy(),
                server.updatedAt());
    }

    private static McpServer withTenant(McpServer server, TenantId tenant) {
        return new McpServer(
                tenant,
                server.id(),
                server.name(),
                server.description(),
                server.transport(),
                server.url(),
                server.headersSecret(),
                server.headersKeyVersion(),
                server.enabled(),
                server.requestTimeoutMillis(),
                server.createdBy(),
                server.createdAt(),
                server.updatedBy(),
                server.updatedAt());
    }

    private static DiscoveredTool discovered(String name, String sha) {
        return new DiscoveredTool(
                name,
                "Reads the " + name + " catalogue",
                "{\"type\":\"object\",\"properties\":{}}",
                "{\"name\":\"" + name + "\"}",
                sha,
                "{}");
    }
}
