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
package com.lightningpom.platform.infra.jdbc.docker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.docker.DockerRegistry;
import com.lightningpom.core.docker.DockerRegistryTakenException;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.security.ResolvedScope;
import com.lightningpom.platform.infra.jdbc.SqliteFixture;
import java.nio.file.Path;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class JdbcDockerRegistryStoreTest {

    private static final Instant AT = Instant.parse("2026-11-12T09:00:00Z");
    private static final TenantId TENANT = TenantId.STANDALONE;

    @Test
    void aRegistryRoundTripsWithinItsTenant(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("registries.db"))) {
            JdbcDockerRegistryStore store = new JdbcDockerRegistryStore(fixture.jdbc());
            DockerRegistry registry = registry(TENANT, "registry.example.com", "sealed-1");
            store.create(registry);

            DockerRegistry read = store.find(TENANT, registry.id()).orElseThrow();
            assertEquals("registry.example.com", read.host());
            assertEquals("ops", read.username());
            assertEquals("sealed-1", read.secret().ciphertext());
            assertEquals(1, read.secret().keyVersion());
            assertEquals(AT, read.createdAt());
            assertEquals(
                    registry.id(),
                    store.findByHost(TENANT, "registry.example.com")
                            .orElseThrow()
                            .id());
            assertEquals(1, store.list(TENANT).size());
            assertTrue(store.list(new TenantId(UUID.randomUUID())).isEmpty());
            assertTrue(store.findByHost(new TenantId(UUID.randomUUID()), "registry.example.com")
                    .isEmpty());
        }
    }

    /**
     * The witness {@code ConstraintIndexInventoryTest} names for {@code uq_docker_registry_host}: the second
     * insert has to meet the index, not a read-then-write in this adapter.
     */
    @Test
    void oneHostPerTenantOnly(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("registries.db"))) {
            JdbcDockerRegistryStore store = new JdbcDockerRegistryStore(fixture.jdbc());
            store.create(registry(TENANT, "registry.example.com", "sealed-1"));

            assertThrows(
                    DockerRegistryTakenException.class,
                    () -> store.create(registry(TENANT, "registry.example.com", "sealed-2")));

            TenantId other = new TenantId(UUID.randomUUID());
            store.create(registry(other, "registry.example.com", "sealed-3"));
            assertEquals(1, store.list(TENANT).size());
            assertEquals(1, store.list(other).size());
        }
    }

    @Test
    void aDeleteOnlyReachesItsOwnTenant(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("registries.db"))) {
            JdbcDockerRegistryStore store = new JdbcDockerRegistryStore(fixture.jdbc());
            DockerRegistry registry = registry(TENANT, "registry.example.com", "sealed-1");
            store.create(registry);

            assertFalse(store.delete(new TenantId(UUID.randomUUID()), registry.id()));
            assertTrue(store.delete(TENANT, registry.id()));
            assertTrue(store.list(TENANT).isEmpty());
        }
    }

    @Test
    void thePageIsScopedToTheCallersRows(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("registries.db"))) {
            JdbcDockerRegistryStore store = new JdbcDockerRegistryStore(fixture.jdbc());
            store.create(registry(TENANT, "registry.example.com", "sealed-1"));
            store.create(registry(TENANT, "harbor.example.com", "sealed-2"));

            var page = store.page(TENANT, ResolvedScope.all(), "user-1", PageRequest.of(1, 20));
            assertEquals(2, page.records().size());
            assertEquals(2, page.total());
            assertTrue(store.page(TENANT, ResolvedScope.empty(), "user-1", PageRequest.of(1, 20))
                    .records()
                    .isEmpty());
        }
    }

    private static DockerRegistry registry(TenantId tenant, String host, String sealed) {
        return new DockerRegistry(UUID.randomUUID(), tenant, host, "ops", new SealedSecret(sealed, 1), "user-1", AT);
    }
}
