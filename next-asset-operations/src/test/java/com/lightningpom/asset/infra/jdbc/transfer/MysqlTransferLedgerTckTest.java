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

import com.lightningpom.core.port.TransferLedger;
import com.lightningpom.platform.infra.jdbc.FlywayMigrator;
import com.lightningpom.platform.infra.jdbc.transfer.JdbcTransferLedger;
import com.lightningpom.platform.tck.TransferLedgerTck;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * The same suite again, this time against the engine the cluster delivery actually runs on.
 *
 * <p>The specific things only this run can see: that the insert-then-update path is entered by a real
 * duplicate-key report rather than SQLite's, that {@code LIMIT ?} binds the way the memory adapter's
 * subList does, and that the age delete matches on milliseconds across the collation the ids are stored
 * under.
 */
@EnabledIfSystemProperty(named = "lightningpom.test.mysql.url", matches = ".+")
class MysqlTransferLedgerTckTest extends TransferLedgerTck {

    static HikariDataSource dataSource;

    @BeforeAll
    static void connect() {
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl(System.getProperty("lightningpom.test.mysql.url"));
        config.setUsername(System.getProperty("lightningpom.test.mysql.username", "root"));
        config.setPassword(System.getProperty("lightningpom.test.mysql.password", ""));
        config.setMaximumPoolSize(1);
        dataSource = new HikariDataSource(config);
        // Migrates here rather than trusting another class to have done it: on an empty database the
        // JUnit class order decides, and that race has already been lost once in this repo.
        new FlywayMigrator(dataSource);
    }

    @AfterAll
    static void close() {
        dataSource.close();
    }

    @Override
    protected TransferLedger freshLedger() {
        try (Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement()) {
            statement.execute("DELETE FROM file_transfer");
        } catch (SQLException e) {
            throw new IllegalStateException("cannot clear file_transfer", e);
        }
        return new JdbcTransferLedger(new JdbcTemplate(dataSource));
    }
}
