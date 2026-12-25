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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.platform.infra.jdbc.FlywayMigrator;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * The same two refusals, on the engine the cluster delivery runs on.
 *
 * <p>Two things are only answerable here, and the second is the reason this class is not just the SQLite one
 * restated: MySQL <em>parsed</em> {@code CHECK} clauses without enforcing them before 8.0.16, so a migration can
 * apply cleanly while guarding nothing. Asking the server which constraints it actually holds, and then trying
 * the write, is the only reading that distinguishes those two states - and this repo has already been caught
 * trusting a constraint that was decorative.
 */
@EnabledIfSystemProperty(named = "lightningpom.test.mysql.url", matches = ".+")
class FileTransferDomainConstraintOnMysqlTest {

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

    @Test
    void theServerItselfReportsBothConstraintsOverTheColumnsTheEnumsOwn() {
        // The clause lives in one view and the table it belongs to in another; asking CHECK_CONSTRAINTS for
        // TABLE_NAME is a grammar error on this server rather than an empty result, so the two are joined.
        List<String> clauses = jdbc().queryForList(
                        "SELECT cc.CHECK_CLAUSE FROM information_schema.CHECK_CONSTRAINTS cc"
                                + " JOIN information_schema.TABLE_CONSTRAINTS tc"
                                + " ON tc.CONSTRAINT_SCHEMA = cc.CONSTRAINT_SCHEMA AND tc.CONSTRAINT_NAME = cc.CONSTRAINT_NAME"
                                + " WHERE tc.CONSTRAINT_SCHEMA = DATABASE() AND tc.TABLE_NAME = 'file_transfer'"
                                + " AND tc.CONSTRAINT_NAME IN ('ck_file_transfer_state', 'ck_file_transfer_direction')"
                                + " ORDER BY tc.CONSTRAINT_NAME",
                        String.class);
        assertEquals(
                2,
                clauses.size(),
                "this server holds " + clauses + " - the migration ran, so if the list is"
                        + " short the engine parsed the CHECK without registering it, which is the pre-8.0.16 shape");
        String joined = String.join(" ", clauses).toUpperCase();
        for (String value : List.of("IN_FLIGHT", "COMPLETED", "FAILED", "CANCELLED", "PUSH", "PULL")) {
            assertTrue(joined.contains(value), "the registered clause no longer names " + value + ": " + clauses);
        }
    }

    @Test
    void anOutOfDomainValueIsRefusedByTheEngineRatherThanByTheReader() {
        DataAccessException stateRefused = assertThrows(
                DataAccessException.class,
                () -> jdbc().update("INSERT INTO file_transfer (transfer_id, tenant_id, agent_id, direction,"
                        + " path_digest, size_bytes, sha256, state, bytes_transferred, detail,"
                        + " opened_at_epoch_millis, updated_at_epoch_millis) VALUES ('mysql-t-bad-state',"
                        + " 'tenant-1', 'agent-1', 'PUSH', 'digest', 10, 'hash', 'WATERSHED', 0, '', 1, 1)"),
                "InnoDB accepted a state outside the enum, so the 400 shape measured earlier is still reachable on"
                        + " the engine the cluster delivery uses");
        assertTrue(
                String.valueOf(stateRefused.getMessage()).toUpperCase().contains("CHECK"),
                "something refused this insert, but not the constraint: " + stateRefused.getMessage());
        assertThrows(
                DataAccessException.class,
                () -> jdbc().update("INSERT INTO file_transfer (transfer_id, tenant_id, agent_id, direction,"
                        + " path_digest, size_bytes, sha256, state, bytes_transferred, detail,"
                        + " opened_at_epoch_millis, updated_at_epoch_millis) VALUES ('mysql-t-bad-direction',"
                        + " 'tenant-1', 'agent-1', 'SIDEWAYS', 'digest', 10, 'hash', 'IN_FLIGHT', 0, '', 1, 1)"),
                "direction is unconstrained on this engine");
        assertEquals(
                0,
                jdbc().queryForObject(
                                "SELECT COUNT(*) FROM file_transfer WHERE transfer_id LIKE" + " 'mysql-t-bad%'",
                                Integer.class),
                "a refused row still landed");
    }
}
