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
package com.lightningpom.system.infra.jdbc.system;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.platform.infra.jdbc.SqliteFixture;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class JdbcPlatformDatabaseTest {

    @Test
    void theInstallationNamesItsEngineAndSnapshotsItself(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("platform.db"))) {
            JdbcPlatformDatabase database = new JdbcPlatformDatabase(fixture.jdbc());
            assertEquals("SQLite", database.vendorName(), "the engine answers for itself, not a configured name");

            fixture.jdbc()
                    .update(
                            "INSERT INTO system_config (config_key, config_value, updated_by,"
                                    + " updated_at_epoch_millis) VALUES (?, ?, ?, ?)",
                            "retention.days",
                            "30",
                            "admin",
                            1L);

            Path snapshot = dir.resolve("snapshot.db");
            database.snapshotTo(snapshot);
            assertTrue(Files.exists(snapshot), "the snapshot is a file the operator can carry away");

            JdbcTemplate copy =
                    new JdbcTemplate(new DriverManagerDataSource("jdbc:sqlite:" + snapshot.toAbsolutePath()));
            assertEquals(
                    "30",
                    copy.queryForObject(
                            "SELECT config_value FROM system_config WHERE config_key = ?",
                            String.class,
                            "retention.days"),
                    "the snapshot carries the rows as they were, so a restore has something to restore");
        }
    }
}
