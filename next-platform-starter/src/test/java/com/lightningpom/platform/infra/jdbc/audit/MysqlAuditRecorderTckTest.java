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

import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.platform.infra.jdbc.DatabaseVendor;
import com.lightningpom.platform.infra.jdbc.FlywayMigrator;
import com.lightningpom.platform.tck.AuditRecorderTck;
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
 * The audit chain suite against InnoDB: the per-tenant head upsert is the MySQL branch of the allocation, so
 * this run proves the contiguous sequence and the chain links hold under the engine the cluster runs on.
 */
@EnabledIfSystemProperty(named = "lightningpom.test.mysql.url", matches = ".+")
class MysqlAuditRecorderTckTest extends AuditRecorderTck {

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

    @Override
    protected AuditRecorder freshStore() {
        try (Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement()) {
            statement.execute("DELETE FROM audit_outbox");
            statement.execute("DELETE FROM audit_event");
            statement.execute("DELETE FROM chain_head");
        } catch (SQLException e) {
            throw new IllegalStateException("cannot clear the audit chain", e);
        }
        return new JdbcAuditRecorder(new JdbcTemplate(dataSource), DatabaseVendor.MYSQL);
    }
}
