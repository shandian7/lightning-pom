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
package com.lightningpom.asset.infra.jdbc.transfer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.platform.infra.jdbc.SqliteFixture;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * The domain of the two enum columns in {@code file_transfer} is answered by the engine, in this file on
 * SQLite. {@code FileTransferDomainConstraintOnMysqlTest} asks the same two questions of InnoDB, and the
 * asymmetry is why both exist: MySQL accepted a {@code CHECK} clause without enforcing it before 8.0.16, so
 * "the migration ran" proves nothing about refusal on that engine, while SQLite's own rebuild is where the
 * risk of losing rows or indexes actually sits.
 *
 * <p>The reason this is worth an engine-level gate rather than a Java-side guard is the consequence that was
 * measured: with no constraint, an out-of-domain row was readable only by throwing, and the advice that
 * catches that throw answers <b>400</b> - a refusal aimed at whoever asked, quoting an enum constant nobody
 * sent. Refusing at the write means that request cannot be produced.
 */
class FileTransferDomainConstraintTest {

    private static final String COLUMNS = "transfer_id, tenant_id, agent_id, direction, path_digest, size_bytes,"
            + " sha256, state, bytes_transferred, detail, opened_at_epoch_millis, updated_at_epoch_millis";

    private static String insert(String id, String state, String direction) {
        return "INSERT INTO file_transfer (" + COLUMNS + ") VALUES ('" + id + "', 'tenant-1', 'agent-1', '" + direction
                + "', 'digest', 10, 'hash', '" + state + "', 0, '', 1, 1)";
    }

    private static SqliteFixture migrated() throws Exception {
        Path file = Path.of("target/domain-" + UUID.randomUUID() + ".db");
        file.toFile().deleteOnExit();
        return new SqliteFixture(file);
    }

    @Test
    void anOutOfDomainStateIsRefusedAtTheWrite() throws Exception {
        try (SqliteFixture fixture = migrated()) {
            JdbcTemplate jdbc = fixture.jdbc();
            DataAccessException refused = assertThrows(
                    DataAccessException.class,
                    () -> jdbc.update(insert("t-bad-state", "WATERSHED", "PUSH")),
                    "a state outside the enum is accepted, so the reader is still the only gate and the"
                            + " request that lists this row will answer 400 for the platform's own table");
            assertTrue(
                    String.valueOf(refused.getMessage()).toUpperCase().contains("CHECK"),
                    "the refusal is not the constraint speaking: " + refused.getMessage());
            assertEquals(
                    0,
                    jdbc.queryForObject("SELECT COUNT(*) FROM file_transfer", Integer.class),
                    "the row was refused but something was still written");
        }
    }

    @Test
    void anOutOfDomainDirectionIsRefusedAtTheWrite() throws Exception {
        try (SqliteFixture fixture = migrated()) {
            JdbcTemplate jdbc = fixture.jdbc();
            DataAccessException refused = assertThrows(
                    DataAccessException.class,
                    () -> jdbc.update(insert("t-bad-direction", "IN_FLIGHT", "SIDEWAYS")),
                    "direction is the other enum column in this table, and it was left out of the rule for the"
                            + " same reason nobody gave: nothing ever said it had one");
            assertTrue(
                    String.valueOf(refused.getMessage()).toUpperCase().contains("DIRECTION"),
                    "the refusal does not name the column it refused: " + refused.getMessage());
        }
    }

    @Test
    void everyStateAndDirectionTheEnumsDeclareStillWrites() throws Exception {
        try (SqliteFixture fixture = migrated()) {
            JdbcTemplate jdbc = fixture.jdbc();
            for (String state : List.of("IN_FLIGHT", "COMPLETED", "FAILED", "CANCELLED")) {
                for (String direction : List.of("PUSH", "PULL")) {
                    jdbc.update(insert("t-" + state + "-" + direction, state, direction));
                }
            }
            assertEquals(
                    8,
                    jdbc.queryForObject("SELECT COUNT(*) FROM file_transfer", Integer.class),
                    "the constrained columns do not accept what the enums declare, so the CHECK list has"
                            + " drifted from Java without the migration saying so");
        }
    }

    /**
     * SQLite has no ALTER TABLE ADD CONSTRAINT, so V11 re-declares the table. That shape can lose the columns
     * added by V7 and V10, or the two indexes dropped with the old table, and neither loss is visible to the
     * code that keeps working without them - a silently missing index shows up as a slow listing, not as a red
     * test.
     */
    @Test
    void theRebuildKeepsEveryColumnAndBothIndexes() throws Exception {
        try (SqliteFixture fixture = migrated()) {
            JdbcTemplate jdbc = fixture.jdbc();
            List<String> columns =
                    jdbc.queryForList("SELECT name FROM pragma_table_info('file_transfer') ORDER BY cid", String.class);
            assertEquals(14, columns.size(), "the rebuilt table carries " + columns);
            assertTrue(
                    columns.containsAll(List.of("cancel_requested", "progress_at_epoch_millis")),
                    "a column added by a later migration was dropped by the rebuild: " + columns);
            List<String> indexes = jdbc.queryForList(
                    "SELECT name FROM sqlite_master WHERE type = 'index' AND tbl_name = 'file_transfer'"
                            + " ORDER BY name",
                    String.class);
            assertTrue(
                    indexes.containsAll(List.of("idx_file_transfer_agent", "idx_file_transfer_age")),
                    "the rebuild left these indexes behind: " + indexes);
        }
    }

    /**
     * The upgrade a real deployment takes: rows first, then V11. Anything that fails here fails on somebody's
     * running instance, not in a fresh test database, so the migration is judged on the tree it arrives at.
     */
    @Test
    void aDatabaseCarryingRowsSurvivesTheRebuild() throws Exception {
        Path file = Path.of("target/domain-upgrade-" + UUID.randomUUID() + ".db");
        file.toFile().deleteOnExit();
        HikariConfig config = new HikariConfig();
        config.setDriverClassName("org.sqlite.JDBC");
        config.setJdbcUrl("jdbc:sqlite:" + file.toAbsolutePath());
        config.setMaximumPoolSize(1);
        try (HikariDataSource dataSource = new HikariDataSource(config)) {
            Flyway.configure()
                    .dataSource(dataSource)
                    .locations("classpath:db/migration/sqlite")
                    .target("10")
                    .load()
                    .migrate();
            JdbcTemplate jdbc = new JdbcTemplate(dataSource);
            jdbc.update(insert("t-old", "IN_FLIGHT", "PUSH"));
            assertEquals(
                    0,
                    jdbc.queryForObject("SELECT COUNT(*) FROM file_transfer", Integer.class)
                                    .intValue()
                            - 1,
                    "the row the pre-V11 tree wrote did not land");

            Flyway.configure()
                    .dataSource(dataSource)
                    .locations("classpath:db/migration/sqlite")
                    .load()
                    .migrate();

            assertEquals(
                    "IN_FLIGHT",
                    jdbc.queryForObject("SELECT state FROM file_transfer WHERE transfer_id = 't-old'", String.class),
                    "the rebuild did not carry the existing row over intact");
            assertNotNull(
                    jdbc.queryForObject(
                            "SELECT progress_at_epoch_millis FROM file_transfer WHERE transfer_id = 't-old'",
                            Long.class),
                    "the column V10 backfilled was lost by V11's re-declaration");
            assertThrows(
                    DataAccessException.class,
                    () -> jdbc.update("UPDATE file_transfer SET state = 'WATERSHED' WHERE transfer_id = 't-old'"),
                    "after the upgrade the engine still lets a rewrite put an unreadable value in the column");
        }
    }
}
