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
package com.lightningpom.asset.infra.jdbc.terminal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.asset.core.terminal.TerminalTicket;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.asset.Asset;
import com.lightningpom.core.asset.AssetAuthType;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.platform.infra.jdbc.SqliteFixture;
import com.lightningpom.platform.infra.jdbc.asset.JdbcAssetStore;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class JdbcTerminalTicketStoreTest {

    private static final Instant NOW = Instant.parse("2026-11-09T12:00:00Z");

    @Test
    void aTicketIsConsumedExactlyOnce(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("tickets.db"))) {
            JdbcTerminalTicketStore store = new JdbcTerminalTicketStore(fixture.jdbc());
            UUID asset = seedAsset(fixture, "edge-1");
            store.create(ticket("digest-1", asset, NOW.plusSeconds(30), NOW));

            TerminalTicket consumed = store.consume("digest-1", NOW).orElseThrow();
            assertEquals(TenantId.STANDALONE, consumed.tenant());
            assertEquals("u-owner", consumed.userId());
            assertEquals(asset, consumed.assetId());
            assertEquals(NOW.plusSeconds(30), consumed.expiresAt());
            assertTrue(store.consume("digest-1", NOW).isEmpty(), "the second presentation must find nothing");
        }
    }

    @Test
    void deletingAnAssetDropsOnlyItsUnconsumedTickets(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("tickets.db"))) {
            JdbcTerminalTicketStore store = new JdbcTerminalTicketStore(fixture.jdbc());
            UUID gone = seedAsset(fixture, "edge-gone");
            UUID kept = seedAsset(fixture, "edge-kept");
            store.create(ticket("gone-1", gone, NOW.plusSeconds(30), NOW));
            store.create(ticket("gone-2", gone, NOW.plusSeconds(30), NOW));
            store.create(ticket("kept-1", kept, NOW.plusSeconds(30), NOW));

            store.deleteForAsset(TenantId.STANDALONE, gone);

            assertTrue(store.consume("gone-1", NOW).isEmpty(), "a deleted asset's ticket is gone");
            assertTrue(store.consume("gone-2", NOW).isEmpty());
            assertTrue(store.consume("kept-1", NOW).isPresent(), "another asset's ticket is untouched");
        }
    }

    @Test
    void anExpiredTicketIsNotConsumed(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("tickets.db"))) {
            JdbcTerminalTicketStore store = new JdbcTerminalTicketStore(fixture.jdbc());
            store.create(ticket("digest-2", seedAsset(fixture, "edge-2"), NOW.plusSeconds(10), NOW));

            assertTrue(
                    store.consume("digest-2", NOW.plusSeconds(10)).isEmpty(),
                    "the expiry is exclusive: at its own instant the ticket is already gone");
            assertTrue(store.consume("digest-2", NOW.plusSeconds(11)).isEmpty());
        }
    }

    @Test
    void issuingPrunesWhatHasAgedOut(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("tickets.db"))) {
            JdbcTerminalTicketStore store = new JdbcTerminalTicketStore(fixture.jdbc());
            UUID asset = seedAsset(fixture, "edge-3");
            store.create(ticket("old", asset, NOW.plusSeconds(5), NOW));

            store.create(ticket("new", asset, NOW.plusSeconds(60), NOW.plusSeconds(10)));

            Integer rows = fixture.jdbc().queryForObject("SELECT COUNT(*) FROM terminal_ticket", Integer.class);
            assertEquals(1, rows);
        }
    }

    @Test
    void liveCountSeesOnlyThisAccountsUnexpiredTickets(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("tickets.db"))) {
            JdbcTerminalTicketStore store = new JdbcTerminalTicketStore(fixture.jdbc());
            UUID asset = seedAsset(fixture, "edge-4");
            store.create(ticket("mine-live", asset, NOW.plusSeconds(30), NOW));
            store.create(ticket("mine-old", asset, NOW.minusSeconds(1), NOW.minusSeconds(60)));
            fixture.jdbc()
                    .update(
                            "INSERT INTO terminal_ticket (token_digest, tenant_id, user_id, asset_id,"
                                    + " expires_at_epoch_millis, created_at_epoch_millis) VALUES (?, ?, ?, ?, ?, ?)",
                            "someone-else",
                            TenantId.STANDALONE.toString(),
                            "u-other",
                            asset.toString(),
                            NOW.plusSeconds(30).toEpochMilli(),
                            NOW.toEpochMilli());

            assertEquals(1, store.liveCount(TenantId.STANDALONE, "u-owner", NOW));
            assertEquals(1, store.liveCount(TenantId.STANDALONE, "u-other", NOW));
        }
    }

    @Test
    void twoTokensDoNotInterfere(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("tickets.db"))) {
            JdbcTerminalTicketStore store = new JdbcTerminalTicketStore(fixture.jdbc());
            UUID asset = seedAsset(fixture, "edge-5");
            store.create(ticket("a", asset, NOW.plusSeconds(30), NOW));
            store.create(ticket("b", asset, NOW.plusSeconds(30), NOW));

            assertTrue(store.consume("a", NOW).isPresent());
            assertTrue(store.consume("b", NOW).isPresent());
        }
    }

    @Test
    void twoConsumersRaceAndOnlyOneWins(@TempDir Path dir) throws Exception {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("tickets.db"))) {
            JdbcTerminalTicketStore store = new JdbcTerminalTicketStore(fixture.jdbc());
            store.create(ticket("race", seedAsset(fixture, "edge-race"), NOW.plusSeconds(30), NOW));

            ExecutorService pool = Executors.newFixedThreadPool(
                    2, Thread.ofPlatform().name("terminal-ticket-race-", 0).factory());
            try {
                CyclicBarrier barrier = new CyclicBarrier(2);
                Callable<Optional<TerminalTicket>> consume = () -> {
                    barrier.await();
                    return store.consume("race", NOW);
                };
                Future<Optional<TerminalTicket>> first = pool.submit(consume);
                Future<Optional<TerminalTicket>> second = pool.submit(consume);
                long winners = (first.get().isPresent() ? 1 : 0) + (second.get().isPresent() ? 1 : 0);
                assertEquals(1, winners, "exactly one handshake may consume the ticket");
            } finally {
                pool.shutdownNow();
            }
        }
    }

    private static UUID seedAsset(SqliteFixture fixture, String name) {
        UUID id = UUID.randomUUID();
        new JdbcAssetStore(fixture.jdbc())
                .create(new Asset(
                        id,
                        TenantId.STANDALONE,
                        name,
                        "10.0.0.1",
                        22,
                        "ops",
                        AssetAuthType.PASSWORD,
                        new SealedSecret("sealed", 1),
                        "SHA-256:abc",
                        null,
                        NOW,
                        "tester",
                        NOW,
                        "tester"));
        return id;
    }

    private static TerminalTicket ticket(String digest, UUID asset, Instant expires, Instant createdAt) {
        return new TerminalTicket(digest, TenantId.STANDALONE, "u-owner", asset, expires, createdAt);
    }
}
