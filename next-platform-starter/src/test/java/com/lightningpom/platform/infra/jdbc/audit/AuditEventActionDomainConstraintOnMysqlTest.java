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

import com.lightningpom.platform.infra.jdbc.FlywayMigrator;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * The audit vocabulary on the engine the cluster delivery runs on.
 *
 * <p>Since V43 the verbs live in the {@code audit_action} reference table and {@code audit_event.action} is a
 * foreign key into it; the CHECK list V16 installed and V20-V39 widened is gone, so a new verb costs one INSERT
 * instead of a constraint over the whole vocabulary. Two things are only answerable here, and the second is why
 * this class is not the SQLite one restated. MySQL parsed {@code CHECK} clauses without enforcing them before
 * 8.0.16, so "the migration ran" is not evidence that anything is guarded: the server is asked which
 * constraints it actually holds, and then the write is tried. And InnoDB is where the declared foreign key is
 * the only gate - SQLite needs triggers because its pragma is per connection, MySQL does not.
 */
@EnabledIfSystemProperty(named = "lightningpom.test.mysql.url", matches = ".+")
class AuditEventActionDomainConstraintOnMysqlTest {

    /** Whether any CHECK at all is left on audit_event - the assertion below expects the list is gone. */
    private static final String CHECK_ON_ACTION = "SELECT CONSTRAINT_NAME FROM information_schema.TABLE_CONSTRAINTS"
            + " WHERE CONSTRAINT_SCHEMA = DATABASE() AND TABLE_NAME = 'audit_event'"
            + " AND CONSTRAINT_NAME = 'ck_audit_event_action'";

    private static final String FOREIGN_KEYS = "SELECT COLUMN_NAME, REFERENCED_TABLE_NAME, REFERENCED_COLUMN_NAME"
            + " FROM information_schema.KEY_COLUMN_USAGE"
            + " WHERE CONSTRAINT_SCHEMA = DATABASE() AND TABLE_NAME = 'audit_event'"
            + " AND REFERENCED_TABLE_NAME = 'audit_action'";

    private static final String INSERT = "INSERT INTO audit_event (tenant_id, seq, event_id, actor, action,"
            + " target, detail, occurred_at_epoch_millis, prev_hash, hash) VALUES (?, ?, ?, 'operator', ?,"
            + " 'target', 'detail', 1, 'prev', 'hash')";

    static HikariDataSource dataSource;

    @BeforeAll
    static void connect() {
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl(System.getProperty("lightningpom.test.mysql.url"));
        config.setUsername(System.getProperty("lightningpom.test.mysql.username", "root"));
        config.setPassword(System.getProperty("lightningpom.test.mysql.password", ""));
        config.setMaximumPoolSize(1);
        dataSource = new HikariDataSource(config);
        new FlywayMigrator(dataSource);
    }

    @AfterAll
    static void close() {
        dataSource.close();
    }

    private static JdbcTemplate jdbc() {
        return new JdbcTemplate(dataSource);
    }

    /**
     * The statement in the server's own words. The CHECK list must be gone, the foreign key must be the one
     * this project declared, and the reference table must be seeded - three facts a migration that merely ran
     * cannot establish on MySQL.
     */
    @Test
    void theServerHoldsTheForeignKeyAndNoneOfTheOldCheckList() {
        assertTrue(
                jdbc().queryForList(CHECK_ON_ACTION, String.class).isEmpty(),
                "the server still holds ck_audit_event_action, so the CHECK V43 drops either never existed or"
                        + " was re-added somewhere after it");

        List<Map<String, Object>> keys = jdbc().queryForList(FOREIGN_KEYS);
        assertEquals(
                1,
                keys.size(),
                "the server reports " + keys + " keys from audit_event to audit_action -"
                        + " a missing one is the engine accepting the clause without registering it, which is exactly"
                        + " the pre-8.0.16 CHECK failure mode this class exists for");
        assertEquals("action", keys.getFirst().get("COLUMN_NAME"), "the key is not over audit_event.action: " + keys);
        assertEquals(
                "code",
                keys.getFirst().get("REFERENCED_COLUMN_NAME"),
                "the key does not point at audit_action.code: " + keys);

        Integer seeded = jdbc().queryForObject("SELECT COUNT(*) FROM audit_action", Integer.class);
        assertTrue(
                seeded >= 31,
                "the reference table holds " + seeded + " verbs, below the 31 the V16 CHECK"
                        + " started with - the seed did not run or was truncated");
    }

    @Test
    void anOutOfVocabularyActionIsRefusedByTheDeclaredKey() {
        String tenant = UUID.randomUUID().toString();
        DataAccessException refused = assertThrows(
                DataAccessException.class,
                () -> jdbc().update(INSERT, tenant, 1L, UUID.randomUUID().toString(), "identity.teleport"),
                "InnoDB accepted a verb outside the vocabulary, so the chain can record an action nobody can"
                        + " look up on the engine the cluster delivery uses");
        assertTrue(
                String.valueOf(refused.getMessage()).toLowerCase().contains("foreign key"),
                "something refused this insert, but not the declared key - a CHECK left somewhere would name"
                        + " itself differently: " + refused.getMessage());
        assertEquals(
                0,
                jdbc().queryForObject("SELECT COUNT(*) FROM audit_event WHERE tenant_id = ?", Integer.class, tenant),
                "a refused row still landed");
    }

    /**
     * The other direction, read from the table the migrations seed: every verb the reference table holds has
     * to be writable. A seed that drifted narrower than Java would refuse a real action at runtime, and only
     * this direction sees that - the vocabulary inventory compares names, not the engine's willingness to
     * accept them.
     */
    @Test
    void everyActionTheReferenceTableHoldsIsWritable() {
        List<String> seeded = jdbc().queryForList("SELECT code FROM audit_action ORDER BY code", String.class);
        assertTrue(
                seeded.size() >= 31,
                "the reference table holds " + seeded.size() + " verbs, below the 31"
                        + " the V16 CHECK started with - the seed did not run or was truncated");
        String tenant = UUID.randomUUID().toString();
        long seq = 1;
        for (String action : seeded) {
            jdbc().update(INSERT, tenant, seq++, UUID.randomUUID().toString(), action);
        }
        assertEquals(
                seeded.size(),
                jdbc().queryForObject("SELECT COUNT(*) FROM audit_event WHERE tenant_id = ?", Integer.class, tenant),
                "the reference table names a verb the chain refuses");
    }
}
