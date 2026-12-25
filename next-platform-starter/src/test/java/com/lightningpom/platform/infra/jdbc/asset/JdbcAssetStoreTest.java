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
package com.lightningpom.platform.infra.jdbc.asset;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.asset.Asset;
import com.lightningpom.core.asset.AssetAuthType;
import com.lightningpom.core.asset.AssetNameTakenException;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.security.ResolvedScope;
import com.lightningpom.platform.infra.jdbc.SqliteFixture;
import java.nio.file.Path;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class JdbcAssetStoreTest {

    private static final Instant AT = Instant.parse("2026-11-09T12:00:00Z");
    private static final TenantId TENANT = TenantId.STANDALONE;

    @Test
    void anAssetRoundTripsWithinItsTenant(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("assets.db"))) {
            JdbcAssetStore store = new JdbcAssetStore(fixture.jdbc());
            Asset asset = asset(TENANT, "edge-1", "sealed-1");
            store.create(asset);

            Asset read = store.find(TENANT, asset.id()).orElseThrow();
            assertEquals("edge-1", read.name());
            assertEquals("10.0.0.1", read.host());
            assertEquals(22, read.port());
            assertEquals("ops", read.username());
            assertEquals(AssetAuthType.PASSWORD, read.authType());
            assertEquals("sealed-1", read.secret().ciphertext());
            assertEquals(1, read.secret().keyVersion());
            assertEquals(AT, read.createdAt());
            assertEquals(
                    1,
                    store.page(TENANT, ResolvedScope.all(), "caller", null, PageRequest.of(1, 200))
                            .records()
                            .size());
            assertTrue(store.page(
                            new TenantId(UUID.randomUUID()),
                            ResolvedScope.all(),
                            "caller",
                            null,
                            PageRequest.of(1, 200))
                    .records()
                    .isEmpty());
            assertTrue(store.find(new TenantId(UUID.randomUUID()), asset.id()).isEmpty());
        }
    }

    @Test
    void aSecondNameIsRefusedPerTenantOnly(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("assets.db"))) {
            JdbcAssetStore store = new JdbcAssetStore(fixture.jdbc());
            store.create(asset(TENANT, "edge-1", "sealed-1"));

            assertThrows(AssetNameTakenException.class, () -> store.create(asset(TENANT, "edge-1", "sealed-2")));

            TenantId other = new TenantId(UUID.randomUUID());
            store.create(asset(other, "edge-1", "sealed-3"));
            assertEquals(
                    1,
                    store.page(TENANT, ResolvedScope.all(), "caller", null, PageRequest.of(1, 200))
                            .records()
                            .size());
            assertEquals(
                    1,
                    store.page(other, ResolvedScope.all(), "caller", null, PageRequest.of(1, 200))
                            .records()
                            .size());
        }
    }

    @Test
    void anUpdateRewritesTheMutableFieldsAndKeepsTheRest(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("assets.db"))) {
            JdbcAssetStore store = new JdbcAssetStore(fixture.jdbc());
            Asset created = asset(TENANT, "edge-1", "sealed-1");
            store.create(created);

            Asset updated = created.withDetails(
                            "edge-2", "10.0.0.9", 2222, "ops2", "moved", AT.plusSeconds(60), "tester2")
                    .withSecret(AssetAuthType.KEY, new SealedSecret("sealed-9", 1), AT.plusSeconds(60), "tester2")
                    .pinHostKey("SHA-256:abc", AT.plusSeconds(60), "tester2");
            assertTrue(store.update(updated, created.updatedAt()));

            Asset read = store.find(TENANT, created.id()).orElseThrow();
            assertEquals("edge-2", read.name());
            assertEquals("10.0.0.9", read.host());
            assertEquals(2222, read.port());
            assertEquals("ops2", read.username());
            assertEquals(AssetAuthType.KEY, read.authType());
            assertEquals("sealed-9", read.secret().ciphertext());
            assertEquals("SHA-256:abc", read.hostKeyFingerprint());
            assertEquals("moved", read.remark());
            assertEquals(AT, read.createdAt());
            assertEquals("tester", read.createdBy());
            assertEquals(AT.plusSeconds(60), read.updatedAt());
            assertEquals("tester2", read.updatedBy());
        }
    }

    /**
     * The defect the revision column exists for: two edits prepared from the same read, both stamped with the
     * same millisecond, so the timestamp predicate alone could not tell them apart. The first write re-stored
     * the value the second was comparing against, the second matched, and the first edit disappeared with no
     * error anywhere. Only one may land now.
     */
    @Test
    void twoWritesPreparedFromTheSameMillisecondCannotBothLand(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("assets.db"))) {
            JdbcAssetStore store = new JdbcAssetStore(fixture.jdbc());
            Asset created = asset(TENANT, "edge-1", "sealed-1");
            store.create(created);

            // Both operators opened the editor in the millisecond the row was created, and the first write is
            // stamped with that same millisecond - the shape that made the old updated_at-only predicate let the
            // second write through.
            Instant sameMillisecond = created.updatedAt();
            Asset winner = created.withDetails("edge-2", "10.0.0.2", 22, "ops", null, sameMillisecond, "t2");
            Asset loser = created.withDetails("edge-3", "10.0.0.3", 22, "ops", null, sameMillisecond, "t3");

            assertTrue(store.update(winner, sameMillisecond), "the first of the two writes has no reason to lose");
            assertFalse(
                    store.update(loser, sameMillisecond),
                    "the second write was prepared from the same snapshot, so it must lose rather than"
                            + " silently overwrite the first");
            assertEquals(
                    "edge-2", store.find(TENANT, created.id()).orElseThrow().name());
            assertEquals(
                    1L,
                    fixture.jdbc()
                            .queryForObject(
                                    "SELECT revision FROM asset WHERE id = ?",
                                    Long.class,
                                    created.id().toString()),
                    "the one write that landed advanced the row's revision exactly once");
        }
    }

    @Test
    void aStaleSnapshotDoesNotOverwriteTheNewerRow(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("assets.db"))) {
            JdbcAssetStore store = new JdbcAssetStore(fixture.jdbc());
            Asset created = asset(TENANT, "edge-1", "sealed-1");
            store.create(created);

            Asset first = created.withDetails("edge-2", "10.0.0.2", 22, "ops", null, AT.plusSeconds(10), "t2");
            assertTrue(store.update(first, created.updatedAt()));

            Asset stale = created.withDetails("edge-3", "10.0.0.3", 22, "ops", null, AT.plusSeconds(20), "t3");
            assertFalse(
                    store.update(stale, created.updatedAt()),
                    "a caller that read the old row must lose, not overwrite the newer edit");
            assertEquals(
                    "edge-2", store.find(TENANT, created.id()).orElseThrow().name());
        }
    }

    @Test
    void deleteReportsWhetherTheRowExisted(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("assets.db"))) {
            JdbcAssetStore store = new JdbcAssetStore(fixture.jdbc());
            Asset created = asset(TENANT, "edge-1", "sealed-1");
            store.create(created);

            assertTrue(store.delete(TENANT, created.id()));
            assertFalse(store.delete(TENANT, created.id()));
            assertTrue(store.find(TENANT, created.id()).isEmpty());
        }
    }

    @Test
    void theStoredColumnHoldsTheSealedValue(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("assets.db"))) {
            JdbcAssetStore store = new JdbcAssetStore(fixture.jdbc());
            Asset created = asset(TENANT, "edge-1", "sealed-1");
            store.create(created);

            String stored = fixture.jdbc()
                    .queryForObject(
                            "SELECT secret_ciphertext FROM asset WHERE id = ?",
                            String.class,
                            created.id().toString());
            assertEquals("sealed-1", stored);
            assertFalse(stored.contains("hunter2"), stored);
        }
    }

    private static Asset asset(TenantId tenant, String name, String sealed) {
        return new Asset(
                UUID.randomUUID(),
                tenant,
                name,
                "10.0.0.1",
                22,
                "ops",
                AssetAuthType.PASSWORD,
                new SealedSecret(sealed, 1),
                null,
                "note",
                AT,
                "tester",
                AT,
                "tester");
    }
}
