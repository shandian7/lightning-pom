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
package com.lightningpom.platform.infra.jdbc.audit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.platform.infra.jdbc.SqliteFixture;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Collectors;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * The audit vocabulary is answered by the engine, in this file on SQLite.
 *
 * <p>Until V43 the verbs were a CHECK list on {@code audit_event.action} (V16, widened by V20-V39), and adding
 * one meant rebuilding the chain table. V43 moves the list into the {@code audit_action} reference table and
 * points {@code audit_event.action} at it with a foreign key: a new verb is one INSERT per dialect, and the
 * engine still refuses a verb Java never declares. Two things are only answerable on this engine and this file
 * measures both. First, SQLite enforces a foreign key only on a connection that set
 * {@code PRAGMA foreign_keys=ON}, which is per connection and cannot be switched on inside a transaction, so
 * the same migration installs triggers that refuse an unseeded verb on every connection. Second, the rebuild
 * V43 has to perform can silently lose the index or the rows it copies, which is the risk V16 documented.
 *
 * <p>Why this is worth a gate at all: the chain is append-only evidence, and a row naming a verb nobody can
 * look up is a row an operator cannot interpret. The Java-side inventory keeps the vocabulary list and its
 * meanings honest; this one keeps the engine refusing what the list does not name.
 */
class AuditEventActionDomainConstraintTest {

    private static final String INSERT = "INSERT INTO audit_event (tenant_id, seq, event_id, actor, action,"
            + " target, detail, occurred_at_epoch_millis, prev_hash, hash) VALUES (?, ?, ?, 'operator', ?,"
            + " 'target', 'detail', 1, 'prev', 'hash')";

    private static SqliteFixture migrated() {
        Path file = Path.of("target/action-domain-" + UUID.randomUUID() + ".db");
        file.toFile().deleteOnExit();
        return new SqliteFixture(file);
    }

    /**
     * The guarantee every connection gets. The fixture opens SQLite the way the standalone delivery does - no
     * pragma - so the trigger is the only thing that can refuse this row; if the foreign key were the sole
     * gate the insert would be accepted and the chain would record an uninterpretable verb.
     */
    @Test
    void anOutOfVocabularyActionIsRefusedOnAConnectionThatNeverEnabledForeignKeys() {
        try (SqliteFixture fixture = migrated()) {
            JdbcTemplate jdbc = fixture.jdbc();
            assertEquals(
                    0,
                    jdbc.queryForObject("PRAGMA foreign_keys", Integer.class),
                    "the test connection now enables foreign keys, so this test can no longer tell whether the"
                            + " trigger or the key refused the row");
            DataAccessException refused = assertThrows(
                    DataAccessException.class,
                    () -> jdbc.update(
                            INSERT,
                            UUID.randomUUID().toString(),
                            1L,
                            UUID.randomUUID().toString(),
                            "identity.teleport"),
                    "a verb outside the vocabulary is accepted, so the chain can record an action nobody can"
                            + " look up and the engine is still not the gate");
            assertTrue(
                    String.valueOf(refused.getMessage()).toUpperCase().contains("ACTION"),
                    "the refusal does not name the column it refused: " + refused.getMessage());
            assertEquals(
                    0,
                    jdbc.queryForObject("SELECT COUNT(*) FROM audit_event", Integer.class),
                    "the row was refused but something was still written");
        }
    }

    /**
     * The other direction, read from the table the migrations seed: every verb the reference table holds has
     * to be writable. A seed that drifted narrower than Java would refuse a real action at runtime, and only
     * this direction sees that - the vocabulary inventory compares names, not the engine's willingness to
     * accept them.
     */
    @Test
    void everyActionTheReferenceTableHoldsIsWritable() {
        try (SqliteFixture fixture = migrated()) {
            JdbcTemplate jdbc = fixture.jdbc();
            List<String> declared = jdbc.queryForList("SELECT code FROM audit_action ORDER BY code", String.class);
            assertTrue(
                    declared.size() >= 31,
                    "the reference table holds " + declared.size() + " verbs, below the"
                            + " 31 the V16 CHECK started with - the seed did not run or was truncated");
            String tenant = UUID.randomUUID().toString();
            long seq = 1;
            for (String action : declared) {
                jdbc.update(INSERT, tenant, seq++, UUID.randomUUID().toString(), action);
            }
            assertEquals(
                    declared.size(),
                    jdbc.queryForObject("SELECT COUNT(*) FROM audit_event WHERE tenant_id = ?", Integer.class, tenant),
                    "the reference table names a verb the chain refuses");
        }
    }

    /**
     * V43 rebuilds the table because SQLite has no ALTER TABLE DROP CONSTRAINT. That shape can lose the index
     * that drops with the old table, and a missing index shows up as a slow listing rather than a red test.
     */
    @Test
    void theRebuildKeepsEveryColumnAndTheIndex() {
        try (SqliteFixture fixture = migrated()) {
            JdbcTemplate jdbc = fixture.jdbc();
            List<String> columns =
                    jdbc.queryForList("SELECT name FROM pragma_table_info('audit_event') ORDER BY cid", String.class);
            assertEquals(11, columns.size(), "the rebuilt table carries " + columns);
            assertTrue(
                    columns.containsAll(List.of(
                            "tenant_id",
                            "seq",
                            "event_id",
                            "actor",
                            "action",
                            "target",
                            "detail",
                            "occurred_at_epoch_millis",
                            "prev_hash",
                            "hash",
                            "service")),
                    "a column was lost: " + columns);
            List<String> indexes = jdbc.queryForList(
                    "SELECT name FROM sqlite_master WHERE type = 'index'" + " AND tbl_name = 'audit_event'",
                    String.class);
            assertTrue(
                    indexes.contains("idx_audit_event_occurred"),
                    "the rebuild left the occurred-at index behind, so every chain listing pays a scan: " + indexes);
        }
    }

    /**
     * Names and a count are not the shape. A rebuild can keep all ten column names and still change an
     * affinity, drop a NOT NULL or lose the composite primary key, and none of those reds anywhere else:
     * SchemaParityTest compares name sets, BoundedColumnInventoryTest reads widths, and a duplicate seq within
     * one tenant would simply be accepted. So the declared shape is read back from the engine itself.
     */
    @Test
    void theRebuildKeepsEveryAffinityNotNullAndTheCompositeKey() {
        try (SqliteFixture fixture = migrated()) {
            JdbcTemplate jdbc = fixture.jdbc();
            List<Map<String, Object>> shape = jdbc.queryForList(
                    "SELECT name, type, \"notnull\", pk FROM pragma_table_info('audit_event') ORDER BY cid");
            Map<String, String> types = Map.ofEntries(
                    Map.entry("tenant_id", "VARCHAR(36)"),
                    Map.entry("seq", "BIGINT"),
                    Map.entry("event_id", "VARCHAR(36)"),
                    Map.entry("actor", "VARCHAR(64)"),
                    Map.entry("action", "VARCHAR(64)"),
                    Map.entry("target", "VARCHAR(256)"),
                    Map.entry("detail", "VARCHAR(2048)"),
                    Map.entry("occurred_at_epoch_millis", "BIGINT"),
                    Map.entry("prev_hash", "VARCHAR(64)"),
                    Map.entry("hash", "VARCHAR(64)"),
                    Map.entry("service", "VARCHAR(64)"));
            assertEquals(
                    new TreeSet<>(types.keySet()),
                    shape.stream()
                            .map(row -> String.valueOf(row.get("name")))
                            .collect(Collectors.toCollection(TreeSet::new)),
                    "the rebuilt column set is not the declared one");
            for (Map<String, Object> row : shape) {
                String name = String.valueOf(row.get("name"));
                assertEquals(
                        types.get(name), String.valueOf(row.get("type")), name + " changed affinity in the rebuild");
                assertEquals(1, ((Number) row.get("notnull")).intValue(), name + " lost its NOT NULL");
            }
            List<String> key = shape.stream()
                    .filter(row -> ((Number) row.get("pk")).intValue() > 0)
                    .sorted(Comparator.comparingInt(row -> ((Number) row.get("pk")).intValue()))
                    .map(row -> String.valueOf(row.get("name")))
                    .toList();
            assertEquals(
                    List.of("service", "tenant_id", "seq"),
                    key,
                    "the composite key is what makes one seq per service and tenant; without it duplicates are accepted");
        }
    }

    /**
     * The shape the rebuild was for: the foreign key is declared where the CHECK used to be, and the triggers
     * that make it hold on a default connection are installed on the new table.
     */
    @Test
    void theRebuildDeclaresTheForeignKeyAndTheTriggersTheDefaultConnectionNeeds() {
        try (SqliteFixture fixture = migrated()) {
            JdbcTemplate jdbc = fixture.jdbc();
            List<Map<String, Object>> keys =
                    jdbc.queryForList("SELECT \"table\", \"from\", \"to\" FROM pragma_foreign_key_list('audit_event')");
            assertEquals(
                    1,
                    keys.size(),
                    "audit_event declares " + keys + " foreign keys; action references"
                            + " audit_action.code exactly once");
            assertEquals("audit_action", keys.getFirst().get("table"));
            assertEquals("action", keys.getFirst().get("from"));
            assertEquals("code", keys.getFirst().get("to"));
            List<String> triggers = jdbc.queryForList(
                    "SELECT name FROM sqlite_master WHERE type = 'trigger' AND tbl_name = 'audit_event'"
                            + " ORDER BY name",
                    String.class);
            assertTrue(
                    triggers.containsAll(List.of("trg_audit_event_action_insert", "trg_audit_event_action_update")),
                    "the foreign key is only a statement on a default SQLite connection - the triggers are what"
                            + " enforce it there, and one of them is gone: " + triggers);
        }
    }

    /**
     * The upgrade a real deployment takes: rows first, then V42, then V43. The row has to arrive intact, and
     * both gates have to be live afterwards - a rebuild that copied rows but lost the triggers would pass the
     * first assertion alone.
     */
    @Test
    void aDatabaseCarryingRowsSurvivesTheRebuild() {
        Path file = Path.of("target/action-upgrade-" + UUID.randomUUID() + ".db");
        file.toFile().deleteOnExit();
        HikariConfig config = new HikariConfig();
        config.setDriverClassName("org.sqlite.JDBC");
        config.setJdbcUrl("jdbc:sqlite:" + file.toAbsolutePath());
        config.setMaximumPoolSize(1);
        try (HikariDataSource dataSource = new HikariDataSource(config)) {
            Flyway.configure()
                    .dataSource(dataSource)
                    .locations("classpath:db/migration/sqlite")
                    .target("42")
                    .load()
                    .migrate();
            JdbcTemplate jdbc = new JdbcTemplate(dataSource);
            jdbc.update(INSERT, "tenant-old", 1L, UUID.randomUUID().toString(), "identity.login");

            Flyway.configure()
                    .dataSource(dataSource)
                    .locations("classpath:db/migration/sqlite")
                    .load()
                    .migrate();

            assertEquals(
                    "identity.login",
                    jdbc.queryForObject("SELECT action FROM audit_event WHERE tenant_id = 'tenant-old'", String.class),
                    "the rebuild did not carry the existing chain row over intact");
            assertThrows(
                    DataAccessException.class,
                    () -> jdbc.update(
                            "UPDATE audit_event SET action = 'identity.teleport' WHERE tenant_id =" + " 'tenant-old'"),
                    "after the upgrade the engine still lets a rewrite put an uninterpretable verb in the" + " chain");
        }
    }

    /**
     * The other upgrade, and the reason the triggers are created before the rows are copied: a database that
     * holds a verb outside the vocabulary fails V43 rather than being carried across. A row can only be there
     * if the CHECK it arrived under was bypassed - the pragma below is how this test reproduces that state -
     * and the rebuild must not bless it silently.
     */
    @Test
    void theUpgradeRefusesToCarryAChainRowTheVocabularyDoesNotName() {
        Path file = Path.of("target/action-upgrade-bad-" + UUID.randomUUID() + ".db");
        file.toFile().deleteOnExit();
        HikariConfig config = new HikariConfig();
        config.setDriverClassName("org.sqlite.JDBC");
        config.setJdbcUrl("jdbc:sqlite:" + file.toAbsolutePath());
        config.setMaximumPoolSize(1);
        try (HikariDataSource dataSource = new HikariDataSource(config)) {
            Flyway.configure()
                    .dataSource(dataSource)
                    .locations("classpath:db/migration/sqlite")
                    .target("42")
                    .load()
                    .migrate();
            JdbcTemplate jdbc = new JdbcTemplate(dataSource);
            jdbc.execute("PRAGMA ignore_check_constraints = ON");
            jdbc.update(INSERT, "tenant-legacy", 1L, UUID.randomUUID().toString(), "identity.teleport");

            assertThrows(
                    FlywayException.class,
                    () -> Flyway.configure()
                            .dataSource(dataSource)
                            .locations("classpath:db/migration/sqlite")
                            .load()
                            .migrate(),
                    "V43 carried a row whose action the vocabulary does not name - the rebuild silently blessed"
                            + " a verb nobody can look up");
        }
    }

    /**
     * The foreign key is not decoration: on a connection that does enable the pragma it is what refuses the
     * write, and the triggers are what that connection has in common with every other one. Dropping the
     * triggers first is what makes this a reading of the key rather than of the trigger.
     */
    @Test
    void theForeignKeyRefusesTheWriteWhenTheConnectionEnablesIt() {
        Path file = Path.of("target/action-fk-under-pragma-" + UUID.randomUUID() + ".db");
        file.toFile().deleteOnExit();
        HikariConfig config = new HikariConfig();
        config.setDriverClassName("org.sqlite.JDBC");
        config.setJdbcUrl("jdbc:sqlite:" + file.toAbsolutePath());
        config.setMaximumPoolSize(1);
        config.setConnectionInitSql("PRAGMA foreign_keys = ON");
        try (HikariDataSource dataSource = new HikariDataSource(config)) {
            Flyway.configure()
                    .dataSource(dataSource)
                    .locations("classpath:db/migration/sqlite")
                    .load()
                    .migrate();
            JdbcTemplate jdbc = new JdbcTemplate(dataSource);
            assertEquals(
                    1,
                    jdbc.queryForObject("PRAGMA foreign_keys", Integer.class),
                    "the connection was configured to enforce foreign keys and did not");
            jdbc.execute("DROP TRIGGER trg_audit_event_action_insert");
            jdbc.execute("DROP TRIGGER trg_audit_event_action_update");
            DataAccessException refused = assertThrows(
                    DataAccessException.class,
                    () -> jdbc.update(
                            INSERT,
                            UUID.randomUUID().toString(),
                            1L,
                            UUID.randomUUID().toString(),
                            "identity.teleport"),
                    "the declared foreign key did not refuse an unseeded verb on a connection that asked for"
                            + " enforcement, so the key points at the wrong table or column");
            assertTrue(
                    String.valueOf(refused.getMessage()).toUpperCase().contains("FOREIGN KEY"),
                    "something refused this insert, but not the declared key: " + refused.getMessage());
            assertEquals(
                    0,
                    jdbc.queryForObject("SELECT COUNT(*) FROM audit_event", Integer.class),
                    "the row was refused but something was still written");
        }
    }
}
