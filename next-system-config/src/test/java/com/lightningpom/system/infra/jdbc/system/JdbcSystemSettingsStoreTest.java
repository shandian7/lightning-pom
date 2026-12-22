package com.lightningpom.system.infra.jdbc.system;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.platform.infra.jdbc.SqliteFixture;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class JdbcSystemSettingsStoreTest {

    @Test
    void aSettingIsWrittenReadAndReplacedUnderItsName(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("settings.db"))) {
            JdbcSystemSettingsStore store = new JdbcSystemSettingsStore(fixture.jdbc());

            assertTrue(store.readAll().isEmpty(), "a fresh installation has no settings yet");
            assertEquals(Optional.empty(), store.read("retention.days"), "an unset name is absent, not empty");

            Instant first = Instant.parse("2026-11-01T00:00:00Z");
            store.write("retention.days", "30", "admin", first);
            assertEquals(Map.of("retention.days", "30"), store.readAll(), "the whole installation's settings");
            assertEquals(Optional.of("30"), store.read("retention.days"));
            assertEquals(
                    "admin",
                    fixture.jdbc()
                            .queryForObject(
                                    "SELECT updated_by FROM system_config WHERE config_key = ?",
                                    String.class,
                                    "retention.days"),
                    "the row remembers who changed it");
            assertEquals(
                    first.toEpochMilli(),
                    fixture.jdbc()
                            .queryForObject(
                                    "SELECT updated_at_epoch_millis FROM system_config WHERE config_key = ?",
                                    Long.class,
                                    "retention.days"),
                    "and when, so the read side can say how stale a setting is");

            store.write("retention.days", "60", "operator", Instant.parse("2026-11-02T00:00:00Z"));
            assertEquals(1, store.readAll().size(), "a second write replaces the row instead of adding one");
            assertEquals(Optional.of("60"), store.read("retention.days"));
            assertEquals(
                    "operator",
                    fixture.jdbc()
                            .queryForObject(
                                    "SELECT updated_by FROM system_config WHERE config_key = ?",
                                    String.class,
                                    "retention.days"),
                    "the replacement records its own author");
        }
    }
}
