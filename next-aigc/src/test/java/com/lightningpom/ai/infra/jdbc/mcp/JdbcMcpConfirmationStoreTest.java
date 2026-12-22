package com.lightningpom.ai.infra.jdbc.mcp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.platform.infra.jdbc.SqliteFixture;
import java.nio.file.Path;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The single-use memory: a token id is accepted exactly once while it lives, refused afterwards, and an expired
 * record neither consumes nor survives the next issue's sweep.
 */
class JdbcMcpConfirmationStoreTest {

    private static final Instant NOW = Instant.parse("2026-12-09T12:00:00Z");

    @Test
    void aTokenIsAcceptedOnceAndThenRefused(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("confirm.db"))) {
            JdbcMcpConfirmationStore store = new JdbcMcpConfirmationStore(fixture.jdbc());

            assertTrue(store.remember("token-a", NOW.plusSeconds(120), NOW));
            assertTrue(store.consume("token-a", NOW), "the first presentation spends the token");
            assertFalse(store.consume("token-a", NOW), "the second presentation finds nothing to delete");
            assertFalse(store.consume("never-issued", NOW), "an unknown id is not spendable");
        }
    }

    @Test
    void anExpiredTokenNeitherConsumesNorSurvivesTheNextIssue(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("confirm-expiry.db"))) {
            JdbcMcpConfirmationStore store = new JdbcMcpConfirmationStore(fixture.jdbc());

            assertTrue(store.remember("expired", NOW.plusSeconds(30), NOW));
            assertFalse(
                    store.consume("expired", NOW.plusSeconds(60)),
                    "an expired token is already useless, and consuming it must not report success");

            assertTrue(store.remember("fresh", NOW.plusSeconds(300), NOW.plusSeconds(60)));
            assertEquals(
                    1,
                    fixture.jdbc().queryForObject("SELECT COUNT(*) FROM mcp_confirmation", Integer.class),
                    "issuing sweeps the expired record, so the table stays bounded by the TTL");
            assertTrue(store.consume("fresh", NOW.plusSeconds(60)));
        }
    }
}
