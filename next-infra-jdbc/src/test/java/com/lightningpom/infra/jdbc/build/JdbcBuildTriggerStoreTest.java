package com.lightningpom.infra.jdbc.build;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.build.BuildTrigger;
import com.lightningpom.core.build.BuildTriggerNameTakenException;
import com.lightningpom.infra.jdbc.SqliteFixture;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The bearer-token build trigger rows (P2#17). The interesting claims are the two unique indexes (a token hash
 * is an address across tenants; a name is unique per config) and the claim statement, which decides revoked,
 * expired and the row's own interval in one update.
 */
class JdbcBuildTriggerStoreTest {

    private static final Instant NOW = Instant.parse("2026-11-22T09:00:00Z");
    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final UUID CONFIG = UUID.randomUUID();
    /** The column carries a CHECK on 64 characters: a digest, never a short stand-in. */
    private static final String HASH_A = "a".repeat(64);

    private static final String HASH_B = "b".repeat(64);

    @Test
    void aTriggerRoundTripsAndIsFoundByItsTokenHash(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("triggers.db"))) {
            JdbcBuildTriggerStore store = new JdbcBuildTriggerStore(fixture.jdbc());
            BuildTrigger trigger = trigger("ci", HASH_A, NOW.plusSeconds(3600), 60);
            store.create(trigger);

            Optional<BuildTrigger> found = store.findByTokenHash(HASH_A);
            assertTrue(found.isPresent());
            assertEquals("ci", found.get().name());
            assertEquals(60, found.get().minIntervalSeconds());
            assertEquals(1, store.list(TENANT, CONFIG).size());
        }
    }

    @Test
    void aSecondRowWithTheSameTokenHashIsRefusedAcrossTenants(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("triggers.db"))) {
            JdbcBuildTriggerStore store = new JdbcBuildTriggerStore(fixture.jdbc());
            store.create(trigger("ci", HASH_A, NOW.plusSeconds(3600), 60));
            BuildTrigger clash = new BuildTrigger(
                    UUID.randomUUID(),
                    new TenantId(UUID.randomUUID()),
                    UUID.randomUUID(),
                    "other",
                    HASH_A,
                    "bt_aaaaaa",
                    60,
                    NOW.plusSeconds(3600),
                    null,
                    null,
                    NOW,
                    "someone");
            // The digest is the address of the public door, so a duplicate would make one token reach two rows.
            assertThrows(BuildTriggerNameTakenException.class, () -> store.create(clash));
        }
    }

    @Test
    void aNameIsUniquePerConfig(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("triggers.db"))) {
            JdbcBuildTriggerStore store = new JdbcBuildTriggerStore(fixture.jdbc());
            store.create(trigger("ci", HASH_A, NOW.plusSeconds(3600), 60));
            assertThrows(
                    BuildTriggerNameTakenException.class,
                    () -> store.create(trigger("ci", HASH_B, NOW.plusSeconds(3600), 60)));
        }
    }

    @Test
    void claimSpendsTheIntervalOnce(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("triggers.db"))) {
            JdbcBuildTriggerStore store = new JdbcBuildTriggerStore(fixture.jdbc());
            store.create(trigger("ci", HASH_A, NOW.plusSeconds(3600), 60));

            assertTrue(store.claim(HASH_A, NOW), "the first use spends the window");
            assertFalse(store.claim(HASH_A, NOW.plusSeconds(30)), "inside the interval is refused");
            assertTrue(store.claim(HASH_A, NOW.plusSeconds(61)), "past the interval is allowed again");
        }
    }

    @Test
    void aRevokedOrExpiredRowCannotBeClaimed(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("triggers.db"))) {
            JdbcBuildTriggerStore store = new JdbcBuildTriggerStore(fixture.jdbc());
            store.create(trigger("ci", HASH_A, NOW.plusSeconds(3600), 0));
            store.revoke(TENANT, CONFIG, store.list(TENANT, CONFIG).getFirst().id(), NOW.plusSeconds(10));
            assertFalse(store.claim(HASH_A, NOW.plusSeconds(20)), "a revoked door stays closed");

            store.create(trigger("expiring", HASH_B, NOW.plusSeconds(30), 0));
            assertFalse(store.claim(HASH_B, NOW.plusSeconds(31)), "an expired door stays closed");
        }
    }

    private static BuildTrigger trigger(String name, String hash, Instant expiresAt, int minIntervalSeconds) {
        return new BuildTrigger(
                UUID.randomUUID(),
                TENANT,
                CONFIG,
                name,
                hash,
                hash.substring(0, Math.min(8, hash.length())),
                minIntervalSeconds,
                expiresAt,
                null,
                null,
                NOW,
                "operator");
    }
}
