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

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.lightningpom.ai.controlplane.mcp.McpCacheLimitException;
import com.lightningpom.ai.controlplane.mcp.McpClientMetrics;
import com.lightningpom.ai.controlplane.mcp.McpClientProvider;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.mcp.McpServer;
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
 * The tenant-scoped client cache ceiling: idle holders make room for a new server, while a holder that still
 * serves a run is never evicted - the acquisition fails with MCP_CACHE_LIMIT instead.
 */
class McpClientProviderCacheTest {

    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final Principal OWNER = new Principal("owner-1", TENANT, Set.of(Role.OWNER));
    private static final Instant AT = Instant.parse("2026-12-10T00:00:00Z");

    @Test
    void anIdleHolderIsEvictedWhenTheTenantCeilingIsReached() throws Exception {
        try (McpTestServer server = new McpTestServer()) {
            McpClientProvider provider = provider(1);
            McpServer first = server(TENANT, "a", server.url());
            McpServer second = server(TENANT, "b", server.url());
            try (McpClientProvider.Lease lease = provider.acquire(OWNER, first)) {
                assertNotNull(lease.client());
            }
            // The released holder no longer holds a reference, so the second server fits the same slot.
            try (McpClientProvider.Lease lease = provider.acquire(OWNER, second)) {
                assertNotNull(lease.client());
            }
        }
    }

    @Test
    void aBusyHolderIsNeverEvictedAndTheAcquisitionFailsInstead() throws Exception {
        try (McpTestServer server = new McpTestServer()) {
            McpClientProvider provider = provider(1);
            McpServer first = server(TENANT, "a", server.url());
            McpServer second = server(TENANT, "b", server.url());
            try (McpClientProvider.Lease busy = provider.acquire(OWNER, first)) {
                assertThrows(McpCacheLimitException.class, () -> provider.acquire(OWNER, second));
            }
            // Once the in-flight run releases its lease the cache accepts the waiting server again.
            try (McpClientProvider.Lease lease = provider.acquire(OWNER, second)) {
                assertNotNull(lease.client());
            }
        }
    }

    @Test
    void anotherTenantsCacheIsNotEvicted() throws Exception {
        try (McpTestServer server = new McpTestServer()) {
            McpClientProvider provider = provider(1);
            TenantId other = new TenantId(java.util.UUID.fromString("22222222-2222-2222-2222-222222222222"));
            Principal otherOwner = new Principal("owner-2", other, Set.of(Role.OWNER));
            try (McpClientProvider.Lease mine = provider.acquire(OWNER, server(TENANT, "a", server.url()));
                    McpClientProvider.Lease theirs = provider.acquire(otherOwner, server(other, "b", server.url()))) {
                assertNotNull(mine.client());
                assertNotNull(theirs.client());
            }
        }
    }

    private static McpClientProvider provider(int maxCachedServersPerTenant) {
        return new McpClientProvider(
                properties(maxCachedServersPerTenant),
                null,
                new McpClientMetrics(new SimpleMeterRegistry()),
                Clock.fixed(AT, ZoneOffset.UTC));
    }

    private static McpServer server(TenantId tenant, String name, String url) {
        UUID id = UUID.nameUUIDFromBytes(name.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        return new McpServer(
                tenant,
                id,
                name,
                null,
                McpServer.STREAMABLE,
                url,
                null,
                null,
                true,
                30_000,
                "owner-1",
                AT,
                "owner-1",
                AT);
    }

    private static McpClientProperties properties(int maxCachedServersPerTenant) {
        return new McpClientProperties(
                true,
                Duration.ofSeconds(10),
                Duration.ofSeconds(15),
                Duration.ofSeconds(30),
                Duration.ofSeconds(5),
                Duration.ofMinutes(10),
                Duration.ofSeconds(2),
                maxCachedServersPerTenant,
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
