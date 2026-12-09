package com.lightningpom.infra.jdbc.terminal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.terminal.TerminalTicket;
import com.lightningpom.infra.jdbc.SqliteFixture;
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
            UUID asset = UUID.randomUUID();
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
            UUID gone = UUID.randomUUID();
            UUID kept = UUID.randomUUID();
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
            store.create(ticket("digest-2", UUID.randomUUID(), NOW.plusSeconds(10), NOW));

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
            store.create(ticket("old", UUID.randomUUID(), NOW.plusSeconds(5), NOW));

            store.create(ticket("new", UUID.randomUUID(), NOW.plusSeconds(60), NOW.plusSeconds(10)));

            Integer rows = fixture.jdbc().queryForObject("SELECT COUNT(*) FROM terminal_ticket", Integer.class);
            assertEquals(1, rows);
        }
    }

    @Test
    void twoTokensDoNotInterfere(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("tickets.db"))) {
            JdbcTerminalTicketStore store = new JdbcTerminalTicketStore(fixture.jdbc());
            store.create(ticket("a", UUID.randomUUID(), NOW.plusSeconds(30), NOW));
            store.create(ticket("b", UUID.randomUUID(), NOW.plusSeconds(30), NOW));

            assertTrue(store.consume("a", NOW).isPresent());
            assertTrue(store.consume("b", NOW).isPresent());
        }
    }

    @Test
    void twoConsumersRaceAndOnlyOneWins(@TempDir Path dir) throws Exception {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("tickets.db"))) {
            JdbcTerminalTicketStore store = new JdbcTerminalTicketStore(fixture.jdbc());
            store.create(ticket("race", UUID.randomUUID(), NOW.plusSeconds(30), NOW));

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

    private static TerminalTicket ticket(String digest, UUID asset, Instant expires, Instant createdAt) {
        return new TerminalTicket(digest, TenantId.STANDALONE, "u-owner", asset, expires, createdAt);
    }
}
