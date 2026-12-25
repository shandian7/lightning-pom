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
package com.lightningpom.identity.infra.jdbc.throttle;

import com.lightningpom.asset.infra.jdbc.throttle.JdbcLoginThrottle;
import com.lightningpom.core.port.LoginThrottle;
import com.lightningpom.identity.tck.LoginThrottleTck;
import com.lightningpom.platform.infra.jdbc.DatabaseVendor;
import com.lightningpom.platform.infra.jdbc.FlywayMigrator;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The same conformance suite the in-memory and SQLite adapters pass, against MySQL.
 *
 * <p>The point is the SQL, which is portable only until someone writes a dialect-specific statement:
 * the DELETE-then-INSERT on a keyed table and the window count are exercised here rather than assumed
 * from the SQLite run.
 */
@EnabledIfSystemProperty(named = "lightningpom.test.mysql.url", matches = ".+")
class MysqlLoginThrottleTckTest extends LoginThrottleTck {

    static HikariDataSource dataSource;

    @BeforeAll
    static void connect() {
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl(System.getProperty("lightningpom.test.mysql.url"));
        config.setUsername(System.getProperty("lightningpom.test.mysql.username", "root"));
        config.setPassword(System.getProperty("lightningpom.test.mysql.password", ""));
        config.setMaximumPoolSize(4);
        dataSource = new HikariDataSource(config);
        // Migrates here rather than relying on another test class having run first: on an empty
        // database the JUnit class order decides, and this class lost that race.
        new FlywayMigrator(dataSource);
    }

    @AfterAll
    static void close() {
        dataSource.close();
    }

    @Override
    protected LoginThrottle freshThrottle() {
        try (Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement()) {
            statement.execute("DELETE FROM login_failure");
            statement.execute("DELETE FROM login_throttle_state");
        } catch (SQLException e) {
            throw new IllegalStateException("cannot clear login_failure", e);
        }
        return new IdentityLoginThrottleAdapter(new JdbcLoginThrottle(
                new JdbcTemplate(dataSource),
                new TransactionTemplate(new DataSourceTransactionManager(dataSource)),
                DatabaseVendor.MYSQL));
    }
}
