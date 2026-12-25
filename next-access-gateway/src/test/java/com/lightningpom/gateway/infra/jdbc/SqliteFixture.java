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
package com.lightningpom.gateway.infra.jdbc;

import com.lightningpom.platform.infra.jdbc.FlywayMigrator;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.nio.file.Path;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Migrates a throwaway SQLite file and hands back a JdbcTemplate for repository tests. One writer
 * on purpose: the audit chain relies on the primary key to reject concurrent appends, and a pool of
 * writers would make outcomes depend on scheduling.
 *
 * <p>The location is spelled out instead of using Flyway's <code>{vendor}</code> placeholder, and
 * the fixture refuses to return unless the baseline really created its tables. Without that guard a
 * resolution mistake shows up as "no such table" far away from the cause, and Flyway's own warning
 * is dropped because this module has no logging binding on the test classpath.
 */
public final class SqliteFixture implements AutoCloseable {

    private static final String[] REQUIRED_TABLES = {
        "tenant",
        "enrollment_code",
        "audit_event",
        "audit_action",
        "agent",
        "app_user",
        "app_user_mfa",
        "app_user_oidc",
        "account_invitation",
        "platform_admin_guard",
        "login_failure",
        "login_throttle_state",
        "chain_head",
        "file_transfer",
        "command_abort",
        "command_running",
        "asset",
        "terminal_ticket",
        "script",
        "script_run"
    };

    private final HikariDataSource dataSource;
    private final JdbcTemplate jdbc;

    public SqliteFixture(Path file) {
        HikariConfig config = new HikariConfig();
        config.setDriverClassName("org.sqlite.JDBC");
        config.setJdbcUrl("jdbc:sqlite:" + file.toAbsolutePath());
        config.setMaximumPoolSize(1);
        this.dataSource = new HikariDataSource(config);

        new FlywayMigrator(this.dataSource);

        this.jdbc = new JdbcTemplate(this.dataSource);

        for (String table : REQUIRED_TABLES) {
            Integer counted = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM sqlite_master WHERE type = 'table' AND name = ?", Integer.class, table);
            if (counted == null || counted != 1) {
                throw new IllegalStateException("migrations did not create " + table);
            }
        }
    }

    public JdbcTemplate jdbc() {
        return jdbc;
    }

    public DataSource dataSource() {
        return dataSource;
    }

    @Override
    public void close() {
        dataSource.close();
    }
}
