package com.lightningpom.system.infra.jdbc.system;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.system.SystemBackup;
import com.lightningpom.platform.infra.jdbc.SqliteFixture;
import java.nio.file.Path;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class JdbcSystemBackupStoreTest {

    @Test
    void aBackupIsCreatedListedFoundUpdatedAndDeleted(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("system.db"))) {
            JdbcSystemBackupStore store = new JdbcSystemBackupStore(fixture.jdbc());
            SystemBackup backup = new SystemBackup(
                    UUID.randomUUID(),
                    1,
                    Instant.parse("2026-11-16T15:00:00Z"),
                    1234,
                    "a".repeat(64),
                    dir.resolve("b.lightningpombak").toString(),
                    null,
                    SystemBackup.Status.READY,
                    "admin",
                    "nightly");
            store.create(backup);

            assertEquals(1, store.list().size());
            assertEquals(backup.id(), store.find(backup.id()).orElseThrow().id());

            store.updateStatus(backup.id(), SystemBackup.Status.RESTORE_STAGED);
            assertEquals(
                    SystemBackup.Status.RESTORE_STAGED,
                    store.find(backup.id()).orElseThrow().status());

            store.delete(backup.id());
            assertTrue(store.find(backup.id()).isEmpty());
            assertTrue(store.list().isEmpty());
        }
    }
}
