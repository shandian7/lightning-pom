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
package com.lightningpom.asset.infra.jdbc.abort;

import com.lightningpom.core.port.CommandAbortStore;
import com.lightningpom.platform.infra.jdbc.FlywayMigrator;
import com.lightningpom.platform.infra.jdbc.abort.JdbcCommandAbortStore;
import com.lightningpom.platform.tck.CommandAbortStoreTck;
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
 * The same suite against the engine the cluster delivery runs on. What only this run can see: that the
 * insert-then-update path is entered by InnoDB's own duplicate-key report, that the reason column's declared
 * width is enforced under STRICT_TRANS_TABLES rather than merely clipped by the port, and that the age delete
 * matches on milliseconds under the collation the ids are stored in.
 */
@EnabledIfSystemProperty(named = "lightningpom.test.mysql.url", matches = ".+")
class MysqlCommandAbortStoreTckTest extends CommandAbortStoreTck {

    static HikariDataSource dataSource;

    @BeforeAll
    static void connect() {
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl(System.getProperty("lightningpom.test.mysql.url"));
        config.setUsername(System.getProperty("lightningpom.test.mysql.username", "root"));
        config.setPassword(System.getProperty("lightningpom.test.mysql.password", ""));
        config.setMaximumPoolSize(1);
        dataSource = new HikariDataSource(config);
        // Migrates here rather than trusting another class to have done it: on an empty database the JUnit
        // class order decides, and that race has already been lost once in this repo.
        new FlywayMigrator(dataSource);
    }

    @AfterAll
    static void close() {
        dataSource.close();
    }

    @Override
    protected CommandAbortStore freshStore() {
        try (Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement()) {
            statement.execute("DELETE FROM command_abort");
        } catch (SQLException e) {
            throw new IllegalStateException("cannot clear command_abort", e);
        }
        return new JdbcCommandAbortStore(new JdbcTemplate(dataSource));
    }
}
