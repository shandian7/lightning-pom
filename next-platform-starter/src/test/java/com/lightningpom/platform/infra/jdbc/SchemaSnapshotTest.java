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
package com.lightningpom.platform.infra.jdbc;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The SQLite half of the schema snapshot gate: migrate a fresh database from zero through the production
 * {@link FlywayMigrator} and compare the normalized tables, columns, indexes and constraints with the
 * committed snapshot. The MySQL and PostgreSQL halves run in their dialect suites (real-engine gates).
 */
class SchemaSnapshotTest {

    @Test
    void sqliteMigratedFromZeroMatchesTheCommittedSchemaSnapshot(@TempDir Path dir) {
        try (HikariDataSource dataSource = dataSource(dir.resolve("schema.db"), null)) {
            new FlywayMigrator(dataSource);
            SchemaSnapshot.assertMatches("sqlite", SchemaSnapshot.capture(dataSource));
        }
    }

    @Test
    void sqliteMigratedFromZeroStillWorksWithForeignKeysEnabled(@TempDir Path dir) {
        try (HikariDataSource dataSource = dataSource(dir.resolve("foreign-keys.db"), "PRAGMA foreign_keys = ON")) {
            new FlywayMigrator(dataSource);
            SchemaSnapshot.assertMatches("sqlite", SchemaSnapshot.capture(dataSource));
        }
    }

    private static HikariDataSource dataSource(Path file, String initSql) {
        HikariConfig config = new HikariConfig();
        config.setDriverClassName("org.sqlite.JDBC");
        config.setJdbcUrl("jdbc:sqlite:" + file.toAbsolutePath());
        config.setMaximumPoolSize(4);
        config.setMinimumIdle(1);
        if (initSql != null) {
            config.setConnectionInitSql(initSql);
        }
        return new HikariDataSource(config);
    }
}
