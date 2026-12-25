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
package com.lightningpom.identity.infra.jdbc.identity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.platform.infra.jdbc.SqliteFixture;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * V44's four identity keys, measured on SQLite rather than read off the migration.
 *
 * <p>{@code app_membership.user_id}, {@code operator_session.user_id}, {@code app_user_oidc.user_id} and
 * {@code app_user_mfa.user_id} are foreign keys into {@code app_user(id)}. On MySQL the migration states them
 * with {@code ADD CONSTRAINT}; on SQLite it has to rebuild the four tables, and the key alone is decoration on a
 * default connection because {@code PRAGMA foreign_keys} is per connection and off by default. So this dialect
 * also installs {@code BEFORE INSERT}/{@code BEFORE UPDATE} triggers, the same mechanism V43 used for the audit
 * vocabulary, and this class measures the enforcement every connection actually gets as well as the declared
 * key a connection that enables the pragma gets.
 *
 * <p>Why a rebuild is the dangerous half: a re-declared table can keep every column name and still lose the
 * composite key, the CHECK on the role, or one of the four session indexes, and nothing else in the build would
 * say so - {@code SchemaParityTest} and {@code BoundedColumnInventoryTest} compare names and widths, not what the
 * engine finally holds. The shape is therefore read back from the engine itself, and the upgrade path is run
 * both ways: lawful rows survive, a row naming no account fails the migration instead of being carried across.
 */
class ForeignKeyIntegrityTest {

    private static final Instant AT = Instant.parse("2026-11-13T11:00:00Z");

    private static final TenantId TENANT = TenantId.STANDALONE;

    private static final List<String> IDENTITY_TABLES =
            List.of("app_membership", "operator_session", "app_user_oidc", "app_user_mfa");

    @Test
    void everyIdentityTableDeclaresTheKeyAndKeepsItsColumnsAndIndexes(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("declared.db"))) {
            JdbcTemplate jdbc = fixture.jdbc();
            assertEquals(
                    0,
                    jdbc.queryForObject("PRAGMA foreign_keys", Integer.class),
                    "the fixture is the delivery's default connection, so the triggers are what this file measures");

            assertEquals(
                    List.of("user_id", "tenant_id", "role", "created_at_epoch_millis"),
                    columns(jdbc, "app_membership"));
            assertEquals(
                    List.of(
                            "id",
                            "session_digest",
                            "user_id",
                            "tenant_id",
                            "created_at_epoch_millis",
                            "last_seen_at_epoch_millis"),
                    columns(jdbc, "operator_session"));
            assertEquals(
                    List.of(
                            "user_id",
                            "issuer",
                            "subject",
                            "email",
                            "created_at_epoch_millis",
                            "last_login_at_epoch_millis"),
                    columns(jdbc, "app_user_oidc"));
            assertEquals(
                    List.of(
                            "user_id",
                            "secret_ciphertext",
                            "confirmed_at_epoch_millis",
                            "last_used_step",
                            "created_at_epoch_millis",
                            "updated_at_epoch_millis"),
                    columns(jdbc, "app_user_mfa"));

            assertEquals(List.of("idx_membership_tenant"), indexes(jdbc, "app_membership"));
            assertEquals(
                    List.of(
                            "ix_operator_session_last_seen",
                            "ix_operator_session_tenant_seen",
                            "ix_operator_session_user_tenant",
                            "uq_operator_session_digest"),
                    indexes(jdbc, "operator_session"));
            assertEquals(List.of("uq_app_user_oidc_user"), indexes(jdbc, "app_user_oidc"));
            assertEquals(List.of(), indexes(jdbc, "app_user_mfa"));

            for (String table : IDENTITY_TABLES) {
                List<Map<String, Object>> keys = jdbc.queryForList(
                        "SELECT \"table\", \"from\", \"to\" FROM pragma_foreign_key_list('" + table + "')");
                assertEquals(
                        1, keys.size(), table + " declares " + keys + " foreign keys, expected user_id -> app_user.id");
                assertEquals("app_user", keys.getFirst().get("table"), table + "'s key names the wrong parent");
                assertEquals("user_id", keys.getFirst().get("from"), table + "'s key is on the wrong column");
                assertEquals("id", keys.getFirst().get("to"), table + "'s key names the wrong parent column");
                assertEquals(
                        List.of("trg_" + table + "_user_insert", "trg_" + table + "_user_update"),
                        jdbc.queryForList(
                                "SELECT name FROM sqlite_master WHERE type = 'trigger' AND tbl_name = ? ORDER BY name",
                                String.class,
                                table),
                        table + " lost a trigger, and a default connection would accept any user_id again");
            }
        }
    }

    /**
     * The refusal every connection gets. No write path in production can produce this row today, so the test
     * states the rule the engine now holds: a person's role, a browser session, an external identity and a TOTP
     * registration all name an account that has to exist. Both directions of the trigger are exercised - an
     * insert naming nothing and an update that would move an existing row onto nothing.
     */
    @Test
    void aRowNamingNoAccountIsRefusedOnADefaultConnection(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("refused.db"))) {
            JdbcTemplate jdbc = fixture.jdbc();
            String missing = UUID.randomUUID().toString();

            for (String table : IDENTITY_TABLES) {
                DataAccessException refused = assertThrows(
                        DataAccessException.class,
                        () -> insertChild(jdbc, table, missing),
                        table + " accepted a row naming an account that was never written");
                assertTrue(
                        String.valueOf(refused.getMessage()).contains("names no app_user row"),
                        table + " was refused by something other than the identity trigger: " + refused.getMessage());
                assertEquals(0, count(jdbc, table), table + " refused the row but something was still written");
            }

            UUID account = account(jdbc, "refused.owner");
            for (String table : IDENTITY_TABLES) {
                insertChild(jdbc, table, account.toString());
            }
            for (String table : IDENTITY_TABLES) {
                assertThrows(
                        DataAccessException.class,
                        () -> jdbc.update("UPDATE " + table + " SET user_id = ?", missing),
                        "an update can move a lawful row onto an account that does not exist: " + table);
                assertEquals(
                        account.toString(),
                        jdbc.queryForObject("SELECT user_id FROM " + table, String.class),
                        table + " was refused but the row moved anyway");
            }
        }
    }

    /** The other direction: the row the platform actually writes is accepted, one table at a time. */
    @Test
    void aRowNamingAnAccountIsAccepted(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("accepted.db"))) {
            JdbcTemplate jdbc = fixture.jdbc();
            UUID account = account(jdbc, "accepted.owner");

            for (String table : IDENTITY_TABLES) {
                insertChild(jdbc, table, account.toString());
                assertEquals(1, count(jdbc, table), table + " refused the lawful row the platform writes");
            }
        }
    }

    /**
     * The upgrade a deployment takes: rows first, then V44. The trigger is created before the rows are copied,
     * so the rebuild validates what it carries - a row naming no account fails the migration instead of being
     * blessed silently. One database per table, so a failure is attributable to the relation that produced it;
     * the lawful-upgrade test below is the control that proves V44 otherwise runs.
     */
    @Test
    void theUpgradeRefusesToCarryARowThatNamesNoAccount(@TempDir Path dir) {
        for (String table : IDENTITY_TABLES) {
            try (HikariDataSource dataSource = dataSource(dir.resolve("upgrade-bad-" + table + ".db"), null)) {
                migrate(dataSource, "43");
                JdbcTemplate jdbc = new JdbcTemplate(dataSource);
                insertChild(jdbc, table, UUID.randomUUID().toString());

                assertThrows(
                        FlywayException.class,
                        () -> migrate(dataSource, null),
                        "V44 carried a " + table + " row whose account does not exist - the rebuild blessed an"
                                + " orphan instead of refusing it");
            }
        }
    }

    /**
     * The lawful half of the same upgrade, and the gate after it: existing rows arrive intact in all four
     * rebuilt tables, and the triggers are live on the other side - a database that copied rows but lost the
     * triggers would pass the first assertion alone.
     */
    @Test
    void theUpgradeCarriesLawfulRowsAndLeavesTheTriggersLive(@TempDir Path dir) {
        try (HikariDataSource dataSource = dataSource(dir.resolve("upgrade-good.db"), null)) {
            migrate(dataSource, "43");
            JdbcTemplate jdbc = new JdbcTemplate(dataSource);
            UUID account = account(jdbc, "upgrade.owner");
            for (String table : IDENTITY_TABLES) {
                insertChild(jdbc, table, account.toString());
            }

            migrate(dataSource, null);

            for (String table : IDENTITY_TABLES) {
                assertEquals(
                        1,
                        jdbc.queryForObject(
                                "SELECT COUNT(*) FROM " + table + " WHERE user_id = ?",
                                Integer.class,
                                account.toString()),
                        table + " lost its row in the rebuild");
            }
            assertThrows(
                    DataAccessException.class,
                    () -> insertChild(jdbc, "app_membership", UUID.randomUUID().toString()),
                    "after the upgrade a default connection still accepts a membership naming no account");
        }
    }

    /**
     * The declared key is not decoration either: on a connection that asked SQLite to enforce foreign keys it
     * is what refuses the write once the triggers are out of the way (dropping them is what makes this a reading
     * of the key rather than of the trigger - V43's test for the same property). If the key pointed at the
     * wrong table or column this insert would be accepted.
     */
    @Test
    void theDeclaredKeyRefusesTheWriteWhenTheConnectionEnablesIt(@TempDir Path dir) {
        try (HikariDataSource dataSource = dataSource(dir.resolve("under-pragma.db"), "PRAGMA foreign_keys = ON")) {
            migrate(dataSource, null);
            JdbcTemplate jdbc = new JdbcTemplate(dataSource);
            assertEquals(
                    1,
                    jdbc.queryForObject("PRAGMA foreign_keys", Integer.class),
                    "the connection was configured to enforce foreign keys and did not");

            jdbc.execute("DROP TRIGGER trg_operator_session_user_insert");
            jdbc.execute("DROP TRIGGER trg_operator_session_user_update");
            DataAccessException refused = assertThrows(
                    DataAccessException.class,
                    () -> insertChild(
                            jdbc, "operator_session", UUID.randomUUID().toString()),
                    "the declared key did not refuse a session naming no account on a connection that asked"
                            + " for enforcement");
            assertTrue(
                    String.valueOf(refused.getMessage()).toUpperCase().contains("FOREIGN KEY"),
                    "something refused this insert, but not the declared key: " + refused.getMessage());
            assertEquals(0, count(jdbc, "operator_session"), "the row was refused but something was still written");
        }
    }

    private static HikariDataSource dataSource(Path file, String connectionInitSql) {
        file.toFile().deleteOnExit();
        HikariConfig config = new HikariConfig();
        config.setDriverClassName("org.sqlite.JDBC");
        config.setJdbcUrl("jdbc:sqlite:" + file.toAbsolutePath());
        config.setMaximumPoolSize(1);
        if (connectionInitSql != null) {
            config.setConnectionInitSql(connectionInitSql);
        }
        return new HikariDataSource(config);
    }

    private static void migrate(HikariDataSource dataSource, String target) {
        var configuration = Flyway.configure().dataSource(dataSource).locations("classpath:db/migration/sqlite");
        if (target != null) {
            configuration = configuration.target(target);
        }
        configuration.load().migrate();
    }

    /** One lawful account row, written directly so the test can name its id before any child row exists. */
    private static UUID account(JdbcTemplate jdbc, String login) {
        UUID id = UUID.randomUUID();
        jdbc.update(
                "INSERT INTO app_user (id, login_name, display_name, password_hash, identity_source, status,"
                        + " password_change_required, created_at_epoch_millis)"
                        + " VALUES (?, ?, ?, 'hash', 'LOCAL', 'ACTIVE', 0, ?)",
                id.toString(),
                login + "-" + UUID.randomUUID(),
                login,
                AT.toEpochMilli());
        return id;
    }

    private static void insertChild(JdbcTemplate jdbc, String table, String userId) {
        long at = AT.toEpochMilli();
        switch (table) {
            case "app_membership" ->
                jdbc.update(
                        "INSERT INTO app_membership (user_id, tenant_id, role, created_at_epoch_millis)"
                                + " VALUES (?, ?, 'OPERATOR', ?)",
                        userId,
                        TENANT.toString(),
                        at);
            case "operator_session" ->
                jdbc.update(
                        "INSERT INTO operator_session (id, session_digest, user_id, tenant_id,"
                                + " created_at_epoch_millis, last_seen_at_epoch_millis) VALUES (?, ?, ?, ?, ?, ?)",
                        UUID.randomUUID().toString(),
                        UUID.randomUUID().toString().replace("-", "")
                                + UUID.randomUUID().toString().replace("-", ""),
                        userId,
                        TENANT.toString(),
                        at,
                        at);
            case "app_user_oidc" ->
                jdbc.update(
                        "INSERT INTO app_user_oidc (user_id, issuer, subject, email, created_at_epoch_millis,"
                                + " last_login_at_epoch_millis) VALUES (?, ?, ?, NULL, ?, NULL)",
                        userId,
                        "https://id-" + UUID.randomUUID() + ".example.test",
                        "subject-" + UUID.randomUUID(),
                        at);
            case "app_user_mfa" ->
                jdbc.update(
                        "INSERT INTO app_user_mfa (user_id, secret_ciphertext, confirmed_at_epoch_millis,"
                                + " last_used_step, created_at_epoch_millis, updated_at_epoch_millis)"
                                + " VALUES (?, 'v1:sealed', NULL, 0, ?, ?)",
                        userId,
                        at,
                        at);
            default -> throw new IllegalArgumentException("not an identity child table: " + table);
        }
    }

    private static List<String> columns(JdbcTemplate jdbc, String table) {
        return jdbc.queryForList("SELECT name FROM pragma_table_info('" + table + "') ORDER BY cid", String.class);
    }

    private static List<String> indexes(JdbcTemplate jdbc, String table) {
        return jdbc.queryForList(
                "SELECT name FROM sqlite_master WHERE type = 'index' AND tbl_name = ? AND name NOT LIKE 'sqlite_%'"
                        + " ORDER BY name",
                String.class, table);
    }

    private static int count(JdbcTemplate jdbc, String table) {
        Integer counted = jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
        return counted == null ? -1 : counted;
    }
}
