package com.lightningpom.infra.jdbc;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.nio.file.Path;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.output.MigrateResult;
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

        MigrateResult result = Flyway.configure()
                .dataSource(this.dataSource)
                .locations("classpath:db/migration/sqlite")
                .load()
                .migrate();

        this.jdbc = new JdbcTemplate(this.dataSource);

        for (String table : REQUIRED_TABLES) {
            Integer counted = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM sqlite_master WHERE type = 'table' AND name = ?", Integer.class, table);
            if (counted == null || counted != 1) {
                throw new IllegalStateException("migrations did not create " + table + " (migrations executed: "
                        + result.migrationsExecuted + ")");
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
