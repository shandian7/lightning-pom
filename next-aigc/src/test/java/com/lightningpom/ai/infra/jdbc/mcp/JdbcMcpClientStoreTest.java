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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.mcp.McpClient;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.security.Role;
import com.lightningpom.platform.infra.jdbc.SqliteFixture;
import java.nio.file.Path;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The MCP client row: create, page, find, revoke and touch, with tenant isolation. */
class JdbcMcpClientStoreTest {

    private static final Instant AT = Instant.parse("2026-12-05T09:00:00Z");
    private static final TenantId TENANT = TenantId.STANDALONE;

    @Test
    void aClientRoundTripsAndRevocationIsATimestamp(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("mcp.db"))) {
            JdbcMcpClientStore store = new JdbcMcpClientStore(fixture.jdbc());
            McpClient client = client(TENANT, "cursor", "Cursor");
            store.create(client);

            assertEquals(1, store.page(TENANT, PageRequest.of(1, 20)).records().size());
            assertEquals("Cursor", store.find(TENANT, client.id()).orElseThrow().name());
            assertEquals(
                    client.id(),
                    store.findByClientId(TENANT, "cursor").orElseThrow().id());
            assertEquals(
                    Role.OPERATOR, store.find(TENANT, client.id()).orElseThrow().role());

            assertTrue(store.revoke(TENANT, client.id(), AT.plusSeconds(60)));
            McpClient revoked = store.find(TENANT, client.id()).orElseThrow();
            assertFalse(revoked.active());
            assertEquals(AT.plusSeconds(60), revoked.revokedAt());
            assertFalse(store.revoke(TENANT, client.id(), AT.plusSeconds(120)));
        }
    }

    @Test
    void touchWritesAtMostOnceAMinuteAndNeverAcrossTenants(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("mcp.db"))) {
            JdbcMcpClientStore store = new JdbcMcpClientStore(fixture.jdbc());
            McpClient client = client(TENANT, "cursor", "Cursor");
            store.create(client);

            store.touch(TENANT, "cursor", AT);
            assertEquals(AT, store.find(TENANT, client.id()).orElseThrow().lastUsedAt());
            store.touch(TENANT, "cursor", AT.plusSeconds(30));
            assertEquals(AT, store.find(TENANT, client.id()).orElseThrow().lastUsedAt());
            store.touch(TENANT, "cursor", AT.plusSeconds(61));
            assertEquals(
                    AT.plusSeconds(61),
                    store.find(TENANT, client.id()).orElseThrow().lastUsedAt());

            TenantId other = new TenantId(UUID.randomUUID());
            assertTrue(store.findByClientId(other, "cursor").isEmpty());
            assertTrue(store.page(other, PageRequest.of(1, 20)).records().isEmpty());
        }
    }

    private static McpClient client(TenantId tenant, String clientId, String name) {
        return new McpClient(
                tenant,
                UUID.randomUUID(),
                clientId,
                name,
                Role.OPERATOR,
                "lpmcp.token",
                "a".repeat(64),
                new SealedSecret("v1:sealed", 1),
                "owner",
                AT,
                null,
                null);
    }
}
