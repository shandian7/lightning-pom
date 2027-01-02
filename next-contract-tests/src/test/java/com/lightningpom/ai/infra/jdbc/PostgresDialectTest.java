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
package com.lightningpom.ai.infra.jdbc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.ai.core.kb.KbChunk;
import com.lightningpom.ai.core.kb.KbDocument;
import com.lightningpom.ai.core.kb.KbHashingEmbedder;
import com.lightningpom.ai.core.kb.KbSourceType;
import com.lightningpom.ai.core.kb.KbStore;
import com.lightningpom.ai.infra.jdbc.kb.JdbcKbStore;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.audit.AuditChain;
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.identity.LoginNameAlreadyTakenException;
import com.lightningpom.core.identity.TenantDisplayNameTakenException;
import com.lightningpom.core.identity.UserAccount;
import com.lightningpom.core.kb.KbDataset;
import com.lightningpom.core.kb.KbDatasetStatus;
import com.lightningpom.core.security.Role;
import com.lightningpom.platform.infra.jdbc.DatabaseVendor;
import com.lightningpom.platform.infra.jdbc.FlywayMigrator;
import com.lightningpom.platform.infra.jdbc.agent.JdbcAgentStore;
import com.lightningpom.platform.infra.jdbc.audit.JdbcAuditRecorder;
import com.lightningpom.platform.infra.jdbc.identity.JdbcTenantStore;
import com.lightningpom.platform.infra.jdbc.identity.JdbcUserStore;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The PostgreSQL side of the three-vendor promise. PostgreSQL ships one terminal-state baseline instead
 * of the 146-step history the other dialects carry, so this class checks the engine-level guarantees that
 * the shared migrations rely on rather than a file-by-file replay.
 *
 * <p>Enabled by pointing it at a server:
 *
 * <pre>
 * mvn -pl next-infra-jdbc -am test \
 *   -Dlightningpom.test.postgresql.url=jdbc:postgresql://127.0.0.1:5432/lightningpom \
 *   -Dlightningpom.test.postgresql.username=... -Dlightningpom.test.postgresql.password=...
 * </pre>
 *
 * <p>Skipped rather than faked when no server is configured - the same opt-in shape as
 * {@link MysqlDialectTest}.
 */
@EnabledIfSystemProperty(named = "lightningpom.test.postgresql.url", matches = ".+")
class PostgresDialectTest {

    private static final Instant AT = Instant.parse("2026-11-02T10:00:00Z");

    private static HikariDataSource dataSource;
    private static JdbcTemplate jdbc;

    @BeforeAll
    static void connectAndMigrate() {
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl(System.getProperty("lightningpom.test.postgresql.url"));
        config.setUsername(System.getProperty("lightningpom.test.postgresql.username", "pz"));
        config.setPassword(System.getProperty("lightningpom.test.postgresql.password", ""));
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
        jdbc.update("DELETE FROM operator_session");
        jdbc.update("DELETE FROM app_user_oidc");
        jdbc.update("DELETE FROM app_user_mfa");
        jdbc.update("DELETE FROM app_membership");
        jdbc.update("DELETE FROM app_user");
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

    @Test
    void theFromZeroSchemaMatchesTheCommittedSnapshot() {
        String snapshot = SchemaSnapshot.captureFreshPostgres(
                System.getProperty("lightningpom.test.postgresql.url"),
                System.getProperty("lightningpom.test.postgresql.username", "pz"),
                System.getProperty("lightningpom.test.postgresql.password", ""));
        SchemaSnapshot.assertMatches("postgresql", snapshot);
    }

    @Test
    void theSingleBaselineRanAndTheVendorWasDetectedFromTheConnection() throws SQLException {
        List<String> applied = jdbc.queryForList(
                "SELECT version FROM flyway_schema_history WHERE success = true ORDER BY installed_rank", String.class);
        assertEquals(
                List.of(
                        "1", "2", "3", "4", "5", "6", "7", "8", "9", "10", "11", "12", "13", "14", "15", "16", "17",
                        "18"),
                applied,
                "the postgresql dialect runs the released baseline and its increments");
        assertEquals("PostgreSQL", dataSource.getConnection().getMetaData().getDatabaseProductName());
        assertEquals(DatabaseVendor.POSTGRESQL, DatabaseVendor.of(dataSource));

        Set<String> tables = new java.util.HashSet<>(jdbc.queryForList(
                "SELECT table_name FROM information_schema.tables WHERE table_schema = current_schema()",
                String.class));
        assertTrue(
                tables.containsAll(Set.of(
                        "tenant",
                        "audit_event",
                        "agent",
                        "app_user",
                        "app_membership",
                        "chain_head",
                        "file_transfer",
                        "command_abort",
                        "asset",
                        "script_run",
                        "service_runtime",
                        "pipeline_definition",
                        "spring_session",
                        "menu_item",
                        "audit_action",
                        "mcp_client",
                        "mcp_server",
                        "mcp_server_tool",
                        "kb_document",
                        "kb_chunk",
                        "kb_dataset",
                        "audit_outbox",
                        "audit_read_event",
                        "saga_step")),
                tables.toString());
        assertTrue(tables.contains("flyway_schema_history"), "flyway created its own history table");
        assertEquals(
                Integer.valueOf(1),
                jdbc.queryForObject("SELECT count(*) FROM pg_extension WHERE extname = 'vector'", Integer.class),
                "V2 creates the pgvector extension the knowledge base column needs");
    }

    /** The strongest claim in the DDL: a bad enum value cannot get in. */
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
            assertTrue(rejected.getMessage().toLowerCase(Locale.ROOT).contains("check"), rejected.getMessage());
        }
    }

    @Test
    void theIdentityForeignKeysAreRegisteredAndRefuseAnAccountThatDoesNotExist() {
        List<String> keys = jdbc.queryForList(
                "SELECT conname FROM pg_constraint WHERE contype = 'f' AND confrelid = 'app_user'::regclass"
                        + " AND conname IN ('fk_app_membership_user', 'fk_operator_session_user',"
                        + " 'fk_app_user_oidc_user', 'fk_app_user_mfa_user') ORDER BY conname",
                String.class);
        assertEquals(
                List.of(
                        "fk_app_membership_user",
                        "fk_app_user_mfa_user",
                        "fk_app_user_oidc_user",
                        "fk_operator_session_user"),
                keys,
                "the four identity keys are not all registered against app_user on postgresql");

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
                    "a membership naming an account that was never written was accepted by postgresql");
        } finally {
            jdbc.update("DELETE FROM app_membership WHERE user_id = ?", account.toString());
            jdbc.update("DELETE FROM app_user WHERE id = ?", account.toString());
        }
    }

    @Test
    void theAuditChainAppendsAndVerifiesOnPostgresql() {
        TenantId tenant = new TenantId(UUID.randomUUID());
        JdbcAuditRecorder audit = new JdbcAuditRecorder(jdbc, DatabaseVendor.POSTGRESQL);

        audit.append(AuditEvent.of(tenant, "operator", "identity.login", "target", "one", AT));
        audit.append(AuditEvent.of(tenant, "operator", "identity.user.create", "target", "two", AT.plusSeconds(1)));
        audit.append(
                AuditEvent.of(tenant, "operator", "identity.password.change", "target", "three", AT.plusSeconds(2)));

        List<AuditChainEntry> chain = audit.chainAfter(tenant, 0, 10);

        assertEquals(3, chain.size());
        assertEquals(
                List.of(1L, 2L, 3L), chain.stream().map(AuditChainEntry::seq).toList());
        assertEquals(AuditChain.GENESIS, chain.getFirst().prevHash());
        assertTrue(AuditChain.firstViolation(chain).isEmpty(), "the chain verifies on postgresql");
    }

    @Test
    void tenantDisplayNamesAreUniqueAndCaseSensitiveOnPostgresqlToo() {
        JdbcTenantStore tenants = new JdbcTenantStore(jdbc);
        TenantId first = new TenantId(UUID.randomUUID());
        TenantId duplicate = new TenantId(UUID.randomUUID());
        TenantId differentCase = new TenantId(UUID.randomUUID());
        String name = "Plant-" + UUID.randomUUID();
        try {
            tenants.create(first, name, AT);
            assertThrows(TenantDisplayNameTakenException.class, () -> tenants.create(duplicate, name, AT));
            tenants.create(differentCase, name.toLowerCase(Locale.ROOT), AT);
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
     * The duplicate arrives as SQLState 23505 on PostgreSQL - the code {@code ConstraintViolations} already
     * reserves - rather than MySQL's 23000 / 1062 pair.
     */
    @Test
    void aDuplicateLoginNameBecomesTheDomainExceptionOnPostgresqlToo() {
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

    @Test
    void revocationRoundTripsThroughThePostgresqlColumnWithoutRewritingLastSeen() {
        JdbcAgentStore agents = new JdbcAgentStore(jdbc);
        AgentId id = AgentId.random();
        agents.save(new AgentRecord(id, TenantId.STANDALONE, "web-pg", "302a0607", "1.0.0", AT, AT, null));

        agents.markRevoked(TenantId.STANDALONE, id, AT.plusSeconds(60));

        AgentRecord read = agents.findById(TenantId.STANDALONE, id).orElseThrow();
        assertTrue(read.isRevoked());
        assertEquals(AT.plusSeconds(60), read.revokedAt());
        assertEquals(AT, read.lastSeenAt());
    }

    @Test
    void theKnowledgeBaseStoresVectorsAndRanksThemInPostgresql() {
        KbStore store = new JdbcKbStore(
                jdbc, new TransactionTemplate(new DataSourceTransactionManager(dataSource)), DatabaseVendor.POSTGRESQL);
        TenantId tenant = new TenantId(UUID.randomUUID());
        UUID documentId = UUID.randomUUID();
        UUID datasetId = UUID.fromString("00000000-0000-0000-0000-000000000001");
        Instant now = Instant.now();
        String content = "backup disk full permissions restore runbook";
        store.createDataset(
                new KbDataset(tenant, datasetId, "Default", null, 5, 0.0, KbDatasetStatus.ACTIVE, "test", now, now));
        KbChunk chunk = new KbChunk(
                tenant,
                UUID.randomUUID(),
                datasetId,
                documentId,
                "Backup runbook",
                KbSourceType.SOP,
                0,
                "Backup",
                content,
                new KbHashingEmbedder().embed(tenant, content),
                6,
                now);
        store.createDocument(
                new KbDocument(
                        tenant, documentId, datasetId, "Backup runbook", KbSourceType.SOP, null, 1, "test", now, now),
                List.of(chunk));
        try {
            List<com.lightningpom.ai.core.kb.KbHit> vector =
                    store.searchVector(tenant, List.of(), new KbHashingEmbedder().embed(tenant, "backup disk"), 3);
            assertFalse(vector.isEmpty(), "pgvector returned no candidate for an exact-token query");
            assertTrue(vector.getFirst().score() > 0, "cosine score should be positive");
            List<com.lightningpom.ai.core.kb.KbHit> text = store.searchText(tenant, List.of(), "backup disk", 3);
            assertFalse(text.isEmpty(), "the GIN full-text expression returned no candidate");
        } finally {
            store.deleteDocument(tenant, documentId);
        }
    }
}
