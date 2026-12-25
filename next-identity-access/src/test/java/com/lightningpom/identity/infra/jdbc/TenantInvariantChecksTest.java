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
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.identity.UserAccount;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Role;
import com.lightningpom.platform.infra.jdbc.DatabaseVendor;
import com.lightningpom.platform.infra.jdbc.FlywayMigrator;
import com.lightningpom.platform.infra.jdbc.SqliteFixture;
import com.lightningpom.platform.infra.jdbc.audit.JdbcAuditRecorder;
import com.lightningpom.platform.infra.jdbc.identity.JdbcTenantStore;
import com.lightningpom.platform.infra.jdbc.identity.JdbcUserStore;
import com.lightningpom.platform.infra.jdbc.tx.RetryingUnitOfWork;
import com.lightningpom.platform.infra.jdbc.tx.SpringUnitOfWork;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;

/**
 * The seven out-of-band questions, executed as a check instead of retyped from the handoff every round.
 *
 * <p>Each real-engine gate this project runs ends with somebody pasting these seven queries and reading the
 * answer as {@code 45 / 0 / 0 / 0 / 0 / 0 / 0}. Two things go wrong with that: the SQL lives in prose, so a
 * renamed column leaves the check matching nothing, and the handoff itself records a retyped check going
 * wrong twice (a wrong table name, then a wrong join). The statements now live in
 * {@code db/checks/tenant-invariants.sql} on the classpath, and this class runs them.
 *
 * <p>What makes this more than a syntax test is that each invariant is <em>broken on purpose</em> with direct
 * SQL and the check has to report it. A query that answers zero whatever the disk holds is the shape of a
 * vacuous guard - and that is precisely the failure this product keeps auditing itself for elsewhere.
 *
 * <p>SQLite runs always; the MySQL case runs when a server is configured, because the file is written in
 * MySQL's flavour and a MySQL-only function would sail through SQLite unnoticed. Measured on this machine: a
 * probe query built with {@code CHAR_LENGTH} died on SQLite with "no such function", which is why the same file
 * is executed on both engines rather than paraphrased per engine.
 */
class TenantInvariantChecksTest {

    private static final String CHECKS = "db/checks/tenant-invariants.sql";
    private static final Instant AT = Instant.parse("2026-11-05T09:00:00Z");

    @Test
    void theFileCarriesExactlyTheSevenNamedChecks() throws IOException {
        List<String> statements = load();
        List<String> names =
                statements.stream().map(TenantInvariantChecksTest::checkName).toList();
        System.out.println("[invariant-checks] statements=" + statements.size() + " names=" + names);
        assertEquals(
                List.of(
                        "tenants_with_owner_rows",
                        "stranded_tenants",
                        "chains_with_gaps",
                        "heads_not_matching_their_last_event",
                        "orphan_memberships",
                        "orphan_transfer_agents",
                        "orphan_session_users"),
                names,
                "the seven checks are named by their outer alias, and the handoff names them too - a check"
                        + " reworded here has to be re-read there, not quietly renamed: " + names);
    }

    @Test
    void aLawfulDatabaseAnswersOneTenantAndSixZeros(@TempDir Path dir) throws IOException {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("lawful.db"))) {
            lawfully(fixture.jdbc(), fixture.dataSource(), DatabaseVendor.SQLITE);
            Map<String, Integer> read = run(fixture.jdbc());
            System.out.println("[invariant-checks] sqlite-lawful=" + read);
            assertEquals(1, read.get("tenants_with_owner_rows"), "the fixture opened one tenant with an OWNER");
            assertEquals(0, read.get("stranded_tenants"), "while that OWNER is ACTIVE nobody is stranded");
            assertEquals(
                    0,
                    read.get("chains_with_gaps"),
                    "three events through the recorder are a dense run" + " starting at 1: " + read);
            assertEquals(
                    0,
                    read.get("heads_not_matching_their_last_event"),
                    "and the head agrees with the" + " newest event of its own tenant");
            for (String orphan : List.of("orphan_memberships", "orphan_transfer_agents", "orphan_session_users")) {
                assertEquals(
                        0,
                        read.get(orphan),
                        "the fixture writes no row that points at an account or" + " machine it never created: "
                                + orphan);
            }
        }
    }

    @Test
    void theStrandCheckReportsTheStateItWasBuiltToCatch(@TempDir Path dir) throws IOException {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("stranded.db"))) {
            UUID person = lawfully(fixture.jdbc(), fixture.dataSource(), DatabaseVendor.SQLITE);
            fixture.jdbc().update("UPDATE app_user SET status = 'DISABLED' WHERE id = ?", person.toString());

            Integer stranded = fixture.jdbc().queryForObject(load().get(1), Integer.class);
            System.out.println("[invariant-checks] sqlite-stranded=" + stranded);
            assertEquals(
                    1,
                    stranded,
                    "the tenant still has an OWNER row and no OWNER who can sign in - the one"
                            + " state nobody outside can undo, so the check has to name it");
            assertEquals(
                    0,
                    fixture.jdbc().queryForObject(load().get(2), Integer.class),
                    "disabling a person moves no sequence number: the chain checks stay clean");
        }
    }

    @Test
    void theGapCheckAndTheHeadCheckReportADisappearedEvent(@TempDir Path dir) throws IOException {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("broken.db"))) {
            lawfully(fixture.jdbc(), fixture.dataSource(), DatabaseVendor.SQLITE);
            JdbcTemplate jdbc = fixture.jdbc();

            jdbc.update("DELETE FROM audit_event WHERE seq = 2");
            Integer gaps = jdbc.queryForObject(load().get(2), Integer.class);
            System.out.println("[invariant-checks] sqlite-gaps=" + gaps);
            assertEquals(
                    1,
                    gaps,
                    "a chain missing its middle link cannot support a page that claims it read"
                            + " back to the founding event");

            jdbc.update(
                    "UPDATE chain_head SET last_hash = ? WHERE tenant_id = ?",
                    "f".repeat(64),
                    TenantId.STANDALONE.toString());
            Integer heads = jdbc.queryForObject(load().get(3), Integer.class);
            System.out.println("[invariant-checks] sqlite-heads=" + heads);
            assertEquals(
                    1,
                    heads,
                    "a head that no longer agrees with its own newest event is a fork waiting to"
                            + " happen, and this check has to see that too");
        }
    }

    /**
     * The gap check has two halves - a hole inside the run, and a run that does not start at 1. Shifting every
     * sequence number is how the second half gets exercised: dense, complete, and still not a chain that can be
     * read back to the founding event.
     */
    @Test
    void theGapCheckAlsoReportsAChainThatDoesNotStartAtOne(@TempDir Path dir) throws IOException {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("shifted.db"))) {
            lawfully(fixture.jdbc(), fixture.dataSource(), DatabaseVendor.SQLITE);
            // +10, not +1: SQLite applies the update row by row, so shifting by one walks seq 1 onto the
            // row still holding 2 and the primary key refuses the statement. Measured the first time this
            // case ran, and it is the same collision a real renumbering would have to plan around.
            fixture.jdbc()
                    .update(
                            "UPDATE audit_event SET seq = seq + 10 WHERE tenant_id = ?",
                            TenantId.STANDALONE.toString());
            fixture.jdbc()
                    .update("UPDATE chain_head SET seq = seq + 10 WHERE tenant_id = ?", TenantId.STANDALONE.toString());

            Integer gaps = fixture.jdbc().queryForObject(load().get(2), Integer.class);
            System.out.println("[invariant-checks] sqlite-shifted=" + gaps);
            assertEquals(
                    1,
                    gaps,
                    "three dense events numbered 2..4 are still a chain that cannot claim it read"
                            + " back to the founding link");
            assertEquals(
                    0,
                    fixture.jdbc().queryForObject(load().get(3), Integer.class),
                    "and the head check is not the one that catches this - each check has its own half to hold");
        }
    }

    /**
     * The three orphan checks were added after the original four, so each one is broken on purpose as well: a
     * query that answers zero whatever the disk holds is the same vacuous guard the four above are written
     * against. These rows are inserted with direct SQL because no production use case creates an orphan - which
     * is exactly what makes them one.
     */
    @Test
    void theOrphanChecksReportRowsThatPointAtNothing(@TempDir Path dir) throws IOException {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("orphans.db"))) {
            lawfully(fixture.jdbc(), fixture.dataSource(), DatabaseVendor.SQLITE);
            JdbcTemplate jdbc = fixture.jdbc();
            String tenant = TenantId.STANDALONE.toString();
            long at = AT.toEpochMilli();

            // V44 refuses an orphan membership or session on every connection. These rows are exactly what the
            // three orphan checks exist for - a database that predates the keys, or one edited out of band -
            // and the queries have to be driven against the state they were written to read. Their triggers are
            // dropped on this fixture only; the transfer orphan below has no key (V44 records why the ledger's
            // port keeps that row writable).
            jdbc.execute("DROP TRIGGER trg_app_membership_user_insert");
            jdbc.execute("DROP TRIGGER trg_operator_session_user_insert");

            jdbc.update(
                    "INSERT INTO app_membership (user_id, tenant_id, role, created_at_epoch_millis)"
                            + " VALUES (?, ?, 'OPERATOR', ?)",
                    UUID.randomUUID().toString(),
                    tenant,
                    at);
            jdbc.update(
                    "INSERT INTO file_transfer (transfer_id, tenant_id, agent_id, direction, path_digest,"
                            + " size_bytes, sha256, state, bytes_transferred, detail, opened_at_epoch_millis,"
                            + " updated_at_epoch_millis)"
                            + " VALUES (?, ?, ?, 'PUSH', ?, 0, ?, 'IN_FLIGHT', 0, '', ?, ?)",
                    UUID.randomUUID().toString(),
                    tenant,
                    UUID.randomUUID().toString(),
                    "a".repeat(64),
                    "b".repeat(64),
                    at,
                    at);
            jdbc.update(
                    "INSERT INTO operator_session (id, session_digest, user_id, tenant_id,"
                            + " created_at_epoch_millis, last_seen_at_epoch_millis) VALUES (?, ?, ?, ?, ?, ?)",
                    UUID.randomUUID().toString(),
                    "c".repeat(64),
                    UUID.randomUUID().toString(),
                    tenant,
                    at,
                    at);

            Map<String, Integer> read = run(jdbc);
            System.out.println("[invariant-checks] sqlite-orphans=" + read);
            assertEquals(
                    1,
                    read.get("orphan_memberships"),
                    "a membership naming an account that was never"
                            + " written has to be reported: the roster join would silently lose that person");
            assertEquals(
                    1,
                    read.get("orphan_transfer_agents"),
                    "a transfer naming a machine the fleet does"
                            + " not know cannot be cancelled through it and is still claimed to be moving");
            assertEquals(
                    1,
                    read.get("orphan_session_users"),
                    "a session outliving its account is exactly the" + " eviction path this check exists to catch");
        }
    }

    /**
     * The same file against real InnoDB, with the two break-the-rule scenarios re-run: the claim is that the
     * answers agree across engines, not that every case repeats.
     */
    @Test
    @EnabledIfSystemProperty(named = "lightningpom.test.mysql.url", matches = ".+")
    void theSameFileReadsAlikeOnRealInnoDB() throws IOException {
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl(System.getProperty("lightningpom.test.mysql.url"));
        config.setUsername(System.getProperty("lightningpom.test.mysql.username", "root"));
        config.setPassword(System.getProperty("lightningpom.test.mysql.password", ""));
        config.setMaximumPoolSize(2);
        try (HikariDataSource dataSource = new HikariDataSource(config)) {
            new FlywayMigrator(dataSource);
            JdbcTemplate jdbc = new JdbcTemplate(dataSource);
            clearTheInvariantTables(jdbc);

            UUID person = lawfully(jdbc, dataSource, DatabaseVendor.MYSQL);
            Map<String, Integer> lawful = run(jdbc);
            System.out.println("[invariant-checks] mysql-lawful=" + lawful);
            assertEquals(
                    Map.of(
                            "tenants_with_owner_rows",
                            1,
                            "stranded_tenants",
                            0,
                            "chains_with_gaps",
                            0,
                            "heads_not_matching_their_last_event",
                            0,
                            "orphan_memberships",
                            0,
                            "orphan_transfer_agents",
                            0,
                            "orphan_session_users",
                            0),
                    lawful,
                    "InnoDB has to answer the seven checks exactly the way SQLite just did");

            jdbc.update("UPDATE app_user SET status = 'DISABLED' WHERE id = ?", person.toString());
            assertEquals(
                    1,
                    jdbc.queryForObject(load().get(1), Integer.class),
                    "the strand check reads the same on InnoDB as on SQLite");

            jdbc.update("DELETE FROM audit_event WHERE seq = 2");
            assertEquals(1, jdbc.queryForObject(load().get(2), Integer.class), "and so does a hole in a chain");

            clearTheInvariantTables(jdbc);
        }
    }

    /**
     * The orphan checks read rows no other invariant is about, so another MySQL class deleting accounts and
     * machines without their dependants would hand this test a finding it did not write. Clear both sides (the
     * dependants and the rows they name) before and after, so the reading is about the fixture in this method.
     */
    private static void clearTheInvariantTables(JdbcTemplate jdbc) {
        jdbc.update("DELETE FROM operator_session");
        jdbc.update("DELETE FROM file_transfer");
        // The identity rows V44 points at app_user: they are children of the account row deleted below, so they
        // go first - InnoDB refuses the account delete while one is left from another class on the same server.
        jdbc.update("DELETE FROM app_user_mfa");
        jdbc.update("DELETE FROM app_user_oidc");
        // audit_outbox shares the (service, tenant_id, seq) key with the chain: clearing audit_event and
        // chain_head without it leaves seq=1 behind, so the next append on a fresh chain collides on insert.
        for (String table :
                List.of("audit_outbox", "app_membership", "audit_event", "chain_head", "app_user", "tenant")) {
            jdbc.update("DELETE FROM " + table);
        }
    }

    /** One tenant, one ACTIVE OWNER, and a three-event chain, all written through the production adapters. */
    private static UUID lawfully(JdbcTemplate jdbc, DataSource dataSource, DatabaseVendor vendor) {
        TenantId tenant = TenantId.STANDALONE;
        UUID person = UUID.randomUUID();
        new JdbcTenantStore(jdbc).create(tenant, "plant one", AT);
        new JdbcUserStore(jdbc)
                .save(UserAccount.local(person, "alice", "Alice", "hash", AT), tenant, Set.of(Role.OWNER), AT);
        JdbcAuditRecorder audit = new JdbcAuditRecorder(jdbc, vendor);
        UnitOfWork unitOfWork =
                new RetryingUnitOfWork(new SpringUnitOfWork(new DataSourceTransactionManager(dataSource)));
        for (int index = 1; index <= 3; index++) {
            int step = index;
            unitOfWork.run(() -> audit.append(AuditEvent.of(
                    tenant,
                    person.toString(),
                    "identity.login",
                    AuditTargets.USER + person,
                    "step " + step,
                    AT.plusSeconds(step))));
        }
        return person;
    }

    private static List<String> load() throws IOException {
        // Read through the classloader rather than Spring's ClassPathResource: this module declares
        // spring-core at compile scope for its own use, and a test-only use of it is what
        // dependency:analyze reports as a non-test-scoped test-only dependency (measured: g1, g2 and g4
        // all failed on that line, with no test red anywhere).
        try (InputStream in = TenantInvariantChecksTest.class.getClassLoader().getResourceAsStream(CHECKS)) {
            assertTrue(in != null, "cannot read " + CHECKS + " from the classpath");
            String text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            // Comments first, then split. A file that explains itself in sentences will contain semicolons,
            // and splitting first would cut a check in half - which is exactly how this loader first read
            // three statements out of four.
            StringBuilder body = new StringBuilder();
            for (String line : text.split("\n")) {
                if (!line.strip().startsWith("--")) {
                    body.append(line).append('\n');
                }
            }
            List<String> out = new ArrayList<>();
            for (String chunk : body.toString().split(";")) {
                String sql = chunk.strip();
                if (sql.toUpperCase().startsWith("SELECT")) {
                    out.add(sql);
                }
            }
            assertEquals(7, out.size(), "expected seven SELECT statements in " + CHECKS + ", read " + out.size());
            return out;
        }
    }

    private static Map<String, Integer> run(JdbcTemplate jdbc) throws IOException {
        Map<String, Integer> out = new LinkedHashMap<>();
        for (String sql : load()) {
            out.put(checkName(sql), jdbc.queryForObject(sql, Integer.class));
        }
        return out;
    }

    /** The outer alias, which is the check's name - the same string the handoff's readings quote. */
    private static String checkName(String sql) {
        String flat = sql.replaceAll("\\s+", " ");
        int at = flat.indexOf(" AS ");
        assertTrue(at >= 0, "a check has to name its own answer: " + flat);
        return flat.substring(at + 4).split("[ \\n]")[0];
    }
}
