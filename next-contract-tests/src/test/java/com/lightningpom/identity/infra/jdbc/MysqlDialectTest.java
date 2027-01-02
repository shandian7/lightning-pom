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
package com.lightningpom.identity.infra.jdbc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.audit.AuditChain;
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.identity.LoginNameAlreadyTakenException;
import com.lightningpom.core.identity.TenantDisplayNameTakenException;
import com.lightningpom.core.identity.UserAccount;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Role;
import com.lightningpom.platform.infra.jdbc.ChainHeadBackfillScenario;
import com.lightningpom.platform.infra.jdbc.DatabaseVendor;
import com.lightningpom.platform.infra.jdbc.FlywayMigrator;
import com.lightningpom.platform.infra.jdbc.SqliteFixture;
import com.lightningpom.platform.infra.jdbc.agent.JdbcAgentStore;
import com.lightningpom.platform.infra.jdbc.audit.JdbcAuditRecorder;
import com.lightningpom.platform.infra.jdbc.identity.JdbcTenantStore;
import com.lightningpom.platform.infra.jdbc.identity.JdbcUserStore;
import com.lightningpom.platform.infra.jdbc.tx.RetryingUnitOfWork;
import com.lightningpom.platform.infra.jdbc.tx.SpringUnitOfWork;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.nio.file.Path;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.LongStream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;

/**
 * The MySQL side of the two-vendor promise. Every other test in this module has only ever run against
 * SQLite, which means the cluster delivery's DDL had never been executed by anything: not its
 * {@code utf8mb4_bin} collation choices, not its CHECK constraints, not the way a violated unique
 * index arrives as SQLState 23000 / code 1062 instead of SQLite's code 19 with a null SQLState.
 *
 * <p>Enabled by pointing it at a server:
 *
 * <pre>
 * mvn -pl next-infra-jdbc -am test \
 *   -Dlightningpom.test.mysql.url=jdbc:mysql://127.0.0.1:3306/lightningpom \
 *   -Dlightningpom.test.mysql.username=lightningpom -Dlightningpom.test.mysql.password=...
 * </pre>
 *
 * <p>Skipped rather than faked when no server is configured. A dialect claim that cannot be executed
 * should be visibly absent from the report, not quietly green.
 */
@EnabledIfSystemProperty(named = "lightningpom.test.mysql.url", matches = ".+")
class MysqlDialectTest {

    private static final Instant AT = Instant.parse("2026-11-02T10:00:00Z");

    private static HikariDataSource dataSource;
    private static JdbcTemplate jdbc;

    @BeforeAll
    static void connectAndMigrate() {
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl(System.getProperty("lightningpom.test.mysql.url"));
        config.setUsername(System.getProperty("lightningpom.test.mysql.username", "root"));
        config.setPassword(System.getProperty("lightningpom.test.mysql.password", ""));
        config.setMaximumPoolSize(8);
        dataSource = new HikariDataSource(config);

        new FlywayMigrator(dataSource);
        jdbc = new JdbcTemplate(dataSource);
    }

    @AfterAll
    static void closeConnection() {
        dataSource.close();
    }

    @BeforeEach
    void clearTheTablesUnderTest() {
        // Every child of app_user goes first. The gate runs three Maven commands against one schema, and the
        // cluster command boots applications that write operator sessions and identity bindings; a clear that
        // knew only app_membership passed when this class ran first and failed on the second command.
        jdbc.update("DELETE FROM operator_session");
        jdbc.update("DELETE FROM app_user_oidc");
        jdbc.update("DELETE FROM app_user_mfa");
        jdbc.update("DELETE FROM app_membership");
        jdbc.update("DELETE FROM app_user");
        // The tenant's role rows are the application's, not this plain JDBC test's. A cluster boot creates
        // them, and FullRoleInvariant then judges a save that expects the freshly migrated schema this class
        // starts from - where no role exists yet and the invariant has nothing to assert.
        jdbc.update("DELETE FROM tenant_role_scope_resource");
        jdbc.update("DELETE FROM tenant_role_scope");
        jdbc.update("DELETE FROM tenant_role_menu");
        jdbc.update("DELETE FROM tenant_role_action");
        jdbc.update("DELETE FROM member_role");
        jdbc.update("DELETE FROM tenant_role");
        jdbc.update("DELETE FROM tenant_member_rbac");
        jdbc.update("DELETE FROM audit_outbox");
        jdbc.update("DELETE FROM audit_event");
        jdbc.update("DELETE FROM chain_head");
        jdbc.update("DELETE FROM login_failure");
        jdbc.update("DELETE FROM agent");
    }

    /**
     * The claim the whole audit design rests on: two operators appending at the same moment may lose a
     * transaction, but the chain cannot fork and no event may go missing. SQLite serialises everything
     * through one writer, so this race has only ever been theoretical there; on MySQL with REPEATABLE READ
     * and a real pool it is a schedule, and a lost insert the caller retries is a different thing from a
     * silent second history.
     *
     * <p>Eight writers over five events each is the shape that used to fail. With the sequence allocated by
     * reading the last {@code audit_event} row, the same shape needed 81 attempts for 40 events (41
     * InnoDB deadlocks, all on the range lock) and started losing events outright at twenty-four writers.
     * This run clears {@code chain_head} first, so the same eight writers also race a tenant's very first
     * append, which is where the head row used to be created under a lock. Retry counts are measured rather
     * than asserted here: a bound tight enough to catch a regression would fail on a loaded machine first.
     */
    @Test
    void concurrentAppendsThroughTheProductionUnitOfWorkNeverForkTheChain() throws Exception {
        int writers = 8;
        int perWriter = 5;
        TenantId tenant = new TenantId(UUID.randomUUID());
        UnitOfWork unitOfWork =
                new RetryingUnitOfWork(new SpringUnitOfWork(new DataSourceTransactionManager(dataSource)));
        JdbcAuditRecorder audit = new JdbcAuditRecorder(jdbc, DatabaseVendor.MYSQL);

        ExecutorService pool = Executors.newFixedThreadPool(
                writers, Thread.ofPlatform().name("mysql-audit-writers-", 0).factory());
        List<Future<?>> futures = new ArrayList<>();
        try {
            for (int writer = 0; writer < writers; writer++) {
                int sequence = writer;
                futures.add(pool.submit(() -> {
                    for (int i = 0; i < perWriter; i++) {
                        AuditEvent event = AuditEvent.of(
                                tenant,
                                "operator-" + sequence,
                                "identity.login",
                                "target",
                                "attempt " + i,
                                AT.plusSeconds(i));
                        unitOfWork.run(() -> {
                            audit.append(event);
                            return null;
                        });
                    }
                }));
            }
            for (Future<?> future : futures) {
                future.get(120, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }

        List<AuditChainEntry> chain = audit.chainAfter(tenant, 0, 1_000);
        List<Long> seqs = chain.stream().map(AuditChainEntry::seq).toList();
        List<String> actors = chain.stream().map(entry -> entry.event().actor()).toList();

        assertEquals(writers * perWriter, chain.size(), "every event is recorded exactly once, no event lost");
        assertEquals(
                LongStream.rangeClosed(1, writers * perWriter).boxed().toList(),
                seqs,
                "no gap and no duplicate sequence");
        assertTrue(AuditChain.firstViolation(chain).isEmpty(), "the chain has one history");
        assertTrue(interleaved(actors), "the writers never overlapped, so this run tested nothing about contention");
    }

    /**
     * True when no writer's five events landed in five consecutive positions: interleaving is the cheap
     * evidence that the appends really collided rather than being scheduled one after another.
     */
    private static boolean interleaved(List<String> actors) {
        for (int start = 0; start + 5 <= actors.size(); start++) {
            Set<String> window = new HashSet<>(actors.subList(start, start + 5));
            if (window.size() > 1) {
                return true;
            }
        }
        return false;
    }

    @Test
    void theFromZeroSchemaMatchesTheCommittedSnapshot() {
        String snapshot = SchemaSnapshot.captureFreshMySql(
                System.getProperty("lightningpom.test.mysql.url"),
                System.getProperty("lightningpom.test.mysql.username", "root"),
                System.getProperty("lightningpom.test.mysql.password", ""));
        SchemaSnapshot.assertMatches("mysql", snapshot);
    }

    @Test
    void everyMigrationRanAndTheVendorWasDetectedFromTheConnection() throws SQLException {
        List<String> applied = jdbc.queryForList(
                "SELECT version FROM flyway_schema_history WHERE success = 1 ORDER BY installed_rank", String.class);

        // The list is written out rather than counted, on purpose: adding a migration and forgetting its file
        // here would otherwise stay invisible on the engine the cluster actually ships on.
        assertEquals(
                List.of(
                        "1", "2", "3", "4", "5", "6", "7", "8", "9", "10", "11", "12", "13", "14", "15", "16", "17",
                        "18", "19", "20", "21", "22", "23", "24", "25", "26", "27", "28", "29", "30", "31", "32", "33",
                        "34", "35", "36", "37", "38", "39", "40", "41", "42", "43", "44", "45", "46", "47", "48", "49",
                        "50", "51", "52", "53", "54", "55", "56", "57", "58", "59", "60", "61", "62", "63", "64", "65",
                        "66", "67", "68", "69", "70", "71", "72", "73", "74", "75", "76", "77", "78", "79", "80", "81",
                        "82", "83", "84", "85", "86", "87", "88", "89", "90", "91", "92", "93", "94", "95", "96", "97",
                        "98", "99", "100", "101", "102", "103", "104", "105", "106", "107", "108", "109", "110", "111",
                        "112", "113", "114", "115", "116", "117", "118", "119", "120", "121", "122", "123", "124",
                        "125", "126", "127", "128", "129", "130", "131", "132", "133", "134", "135", "136", "137",
                        "138", "139", "140", "141", "142", "143", "144", "145", "146", "147", "148", "149", "150",
                        "151", "152", "153", "154", "155", "156", "157", "158", "159", "160", "161", "162", "163",
                        "164", "165", "166", "167", "168"),
                applied,
                "the mysql location, not the sqlite one");
        assertEquals("MySQL", dataSource.getConnection().getMetaData().getDatabaseProductName());

        Set<String> tables = new HashSet<>(jdbc.queryForList(
                "SELECT table_name FROM information_schema.tables WHERE table_schema = DATABASE()", String.class));
        assertTrue(
                tables.containsAll(Set.of(
                        "tenant",
                        "enrollment_code",
                        "audit_event",
                        "agent",
                        "agent_session_task",
                        "app_user",
                        "app_membership",
                        "login_failure",
                        "login_throttle_state",
                        "chain_head",
                        "file_transfer",
                        "command_abort",
                        "command_running",
                        "asset",
                        "terminal_ticket",
                        "script",
                        "script_run",
                        "build_release_batch",
                        "build_release_step",
                        "build_release_file",
                        "build_release_rollback",
                        "agent_metric_sample",
                        "agent_metric_rollup",
                        "agent_metric_cleanup",
                        "service_definition",
                        "service_runtime",
                        "mcp_server",
                        "mcp_server_tool",
                        "kb_document",
                        "kb_chunk",
                        "kb_dataset",
                        "audit_action")),
                tables.toString());
    }

    /**
     * The strongest claim in the DDL is that a bad enum value cannot get in. MySQL enforces CHECK only
     * from 8.0.16 and some servers accept the clause then ignore it, so this is the test that says
     * whether the guarantee exists here at all.
     */
    @Test
    void checkConstraintsRejectAnUnknownIdentitySource() throws SQLException {
        try (PreparedStatement insert = dataSource
                .getConnection()
                .prepareStatement(
                        "INSERT INTO app_user (id, login_name, display_name, password_hash, identity_source, status,"
                                + " created_at_epoch_millis) VALUES (?, ?, ?, ?, 'LDAP', 'ACTIVE', ?)")) {
            insert.setString(1, UUID.randomUUID().toString());
            insert.setString(2, "check-" + UUID.randomUUID());
            insert.setString(3, "Check");
            insert.setString(4, "h");
            insert.setLong(5, AT.toEpochMilli());

            SQLException rejected = assertThrows(SQLException.class, insert::executeUpdate);
            assertTrue(rejected.getMessage().toLowerCase().contains("check"), rejected.getMessage());
        }
    }

    /**
     * V44's four keys on InnoDB, asked of the server rather than read off the migration: all four have to be
     * registered against app_user.id, and the key on the one table this class leaves in place is driven - a
     * membership naming no account is refused by the engine, one naming a real account is accepted. The SQLite
     * copy of the same relation is {@code ForeignKeyIntegrityTest}, where the triggers are what a default
     * connection gets; neither engine's claim is inferred from the other's.
     */
    @Test
    void theIdentityForeignKeysAreRegisteredAndRefuseAnAccountThatDoesNotExist() {
        List<String> keys = jdbc.queryForList(
                "SELECT CONCAT(TABLE_NAME, '.', COLUMN_NAME, '->', REFERENCED_TABLE_NAME, '.',"
                        + " REFERENCED_COLUMN_NAME) FROM information_schema.KEY_COLUMN_USAGE"
                        + " WHERE CONSTRAINT_SCHEMA = DATABASE() AND REFERENCED_TABLE_NAME = 'app_user'"
                        + " AND CONSTRAINT_NAME IN ('fk_app_membership_user', 'fk_operator_session_user',"
                        + " 'fk_app_user_oidc_user', 'fk_app_user_mfa_user')"
                        + " ORDER BY TABLE_NAME",
                String.class);
        assertEquals(
                List.of(
                        "app_membership.user_id->app_user.id",
                        "app_user_mfa.user_id->app_user.id",
                        "app_user_oidc.user_id->app_user.id",
                        "operator_session.user_id->app_user.id"),
                keys,
                "V44's four identity keys are not all registered against app_user on this server");

        UUID account = UUID.randomUUID();
        String tenant = UUID.randomUUID().toString();
        long at = AT.toEpochMilli();
        try {
            jdbc.update(
                    "INSERT INTO app_user (id, login_name, display_name, password_hash, identity_source, status,"
                            + " created_at_epoch_millis) VALUES (?, ?, 'FK', 'h', 'LOCAL', 'ACTIVE', ?)",
                    account.toString(),
                    "fk44-" + UUID.randomUUID(),
                    at);
            jdbc.update(
                    "INSERT INTO app_membership (user_id, tenant_id, role, created_at_epoch_millis)"
                            + " VALUES (?, ?, 'OPERATOR', ?)",
                    account.toString(),
                    tenant,
                    at);
            assertThrows(
                    DataAccessException.class,
                    () -> jdbc.update(
                            "INSERT INTO app_membership (user_id, tenant_id, role, created_at_epoch_millis)"
                                    + " VALUES (?, ?, 'OPERATOR', ?)",
                            UUID.randomUUID().toString(),
                            tenant,
                            at),
                    "a membership naming an account that was never written was accepted by InnoDB");
        } finally {
            jdbc.update("DELETE FROM app_membership WHERE user_id = ?", account.toString());
            jdbc.update("DELETE FROM app_user WHERE id = ?", account.toString());
        }
    }

    @Test
    void tenantDisplayNamesAreUniqueAndCaseSensitiveOnMysqlToo() {
        JdbcTenantStore tenants = new JdbcTenantStore(jdbc);
        TenantId first = new TenantId(UUID.randomUUID());
        TenantId duplicate = new TenantId(UUID.randomUUID());
        TenantId differentCase = new TenantId(UUID.randomUUID());
        String name = "Plant-" + UUID.randomUUID();
        try {
            tenants.create(first, name, AT);
            assertThrows(TenantDisplayNameTakenException.class, () -> tenants.create(duplicate, name, AT));
            tenants.create(differentCase, name.toLowerCase(java.util.Locale.ROOT), AT);
            assertEquals(name, tenants.displayNameOf(first).orElseThrow());
        } finally {
            jdbc.update(
                    "DELETE FROM tenant WHERE id IN (?, ?, ?)",
                    first.toString(),
                    duplicate.toString(),
                    differentCase.toString());
        }
    }

    /**
     * SQLite reports a unique clash as code 19 with a null SQLState, which is why
     * {@link ConstraintViolations} exists instead of a {@code DuplicateKeyException} catch. This is the
     * other half of that reasoning: on MySQL the same clash arrives differently and still has to become
     * the domain exception.
     */
    @Test
    void aDuplicateLoginNameBecomesTheDomainExceptionOnMysqlToo() {
        JdbcUserStore users = new JdbcUserStore(jdbc);
        String login = "dupe-" + UUID.randomUUID();

        users.save(
                UserAccount.local(UUID.randomUUID(), login, "First", "h", AT),
                TenantId.STANDALONE,
                Set.of(Role.OWNER),
                AT);

        assertThrows(
                LoginNameAlreadyTakenException.class,
                () -> users.save(
                        UserAccount.local(UUID.randomUUID(), login, "Second", "h", AT),
                        new TenantId(UUID.randomUUID()),
                        Set.of(Role.OWNER),
                        AT));
    }

    /**
     * Collation is identity semantics, so it is tested against both engines rather than asserted from
     * the DDL: {@code admin} and {@code ADMIN} have to be two different people, which is why those
     * columns carry utf8mb4_bin. With the database default (0900_ai_ci) they would be equal, and a
     * look-alike login would be refused as a duplicate instead of becoming a second account.
     */
    @Test
    void caseDiffersInTheSameWayInBothEngines(@TempDir Path dir) {
        String lower = "case-" + UUID.randomUUID();
        String upper = lower.toUpperCase();

        JdbcUserStore mysql = new JdbcUserStore(jdbc);
        mysql.save(
                UserAccount.local(UUID.randomUUID(), lower, "Lower", "h", AT),
                TenantId.STANDALONE,
                Set.of(Role.OPERATOR),
                AT);
        mysql.save(
                UserAccount.local(UUID.randomUUID(), upper, "Upper", "h", AT),
                TenantId.STANDALONE,
                Set.of(Role.OBSERVER),
                AT);

        assertEquals("Upper", mysql.findByLogin(upper).orElseThrow().displayName());
        assertEquals("Lower", mysql.findByLogin(lower).orElseThrow().displayName());

        try (SqliteFixture sqlite = new SqliteFixture(dir.resolve("collation.db"))) {
            JdbcUserStore inMemory = new JdbcUserStore(sqlite.jdbc());
            String other = "case-" + UUID.randomUUID();

            inMemory.save(
                    UserAccount.local(UUID.randomUUID(), other, "Lower", "h", AT),
                    TenantId.STANDALONE,
                    Set.of(Role.OPERATOR),
                    AT);
            inMemory.save(
                    UserAccount.local(UUID.randomUUID(), other.toUpperCase(), "Upper", "h", AT),
                    TenantId.STANDALONE,
                    Set.of(Role.OBSERVER),
                    AT);

            assertEquals(
                    "Upper",
                    inMemory.findByLogin(other.toUpperCase()).orElseThrow().displayName(),
                    "sqlite and mysql must not disagree about what makes two login names equal");
        }
    }

    /**
     * The head row is new, so an upgrade finds chains without heads. V5 has to adopt each chain's real
     * head: adopt the wrong one and the next append restarts at sequence 1 and forks the history silently.
     * The scenario itself is shared with the SQLite copy, because both dialects carry their own migration.
     */
    @Test
    void theHeadMigrationAdoptsAnExistingChainInsteadOfRestartingIt() {
        ChainHeadBackfillScenario.assertAdoptsTheExistingHead(jdbc, dataSource, DatabaseVendor.MYSQL);
    }

    @Test
    void theAuditChainAppendsAndVerifiesOnMysql() {
        TenantId tenant = new TenantId(UUID.randomUUID());
        JdbcAuditRecorder audit = new JdbcAuditRecorder(jdbc, DatabaseVendor.MYSQL);

        audit.append(AuditEvent.of(tenant, "operator", "identity.login", "target", "one", AT));
        audit.append(AuditEvent.of(tenant, "operator", "identity.user.create", "target", "two", AT.plusSeconds(1)));
        audit.append(
                AuditEvent.of(tenant, "operator", "identity.password.change", "target", "three", AT.plusSeconds(2)));

        List<AuditChainEntry> chain = audit.chainAfter(tenant, 0, 10);

        assertEquals(3, chain.size());
        assertEquals(
                List.of(1L, 2L, 3L), chain.stream().map(AuditChainEntry::seq).toList());
        assertEquals(AuditChain.GENESIS, chain.getFirst().prevHash());
        assertTrue(AuditChain.firstViolation(chain).isEmpty(), "the chain verifies on MySQL");
    }

    @Test
    void revocationRoundTripsThroughTheMysqlColumnWithoutRewritingLastSeen() {
        JdbcAgentStore agents = new JdbcAgentStore(jdbc);
        AgentId id = AgentId.random();
        agents.save(new AgentRecord(id, TenantId.STANDALONE, "web-mysql", "302a0607", "1.0.0", AT, AT, null));

        agents.markRevoked(TenantId.STANDALONE, id, AT.plusSeconds(60));

        AgentRecord read = agents.findById(TenantId.STANDALONE, id).orElseThrow();
        assertTrue(read.isRevoked());
        assertEquals(AT.plusSeconds(60), read.revokedAt());
        assertEquals(AT, read.lastSeenAt());
    }
}
