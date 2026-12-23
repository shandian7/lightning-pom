package com.lightningpom.asset.infra.jdbc.abort;

import com.lightningpom.core.port.RunningCommandStore;
import com.lightningpom.platform.infra.jdbc.FlywayMigrator;
import com.lightningpom.platform.infra.jdbc.abort.JdbcRunningCommandStore;
import com.lightningpom.platform.tck.RunningCommandStoreTck;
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
 * The same suite on the engine the cluster delivery runs on. What only this run can see: that the composite
 * primary key really is two columns under InnoDB's collation, that the {@code NOT IN} list binds the way the
 * memory adapter's set difference does, and that {@code LIMIT ?} pages the same answer.
 */
@EnabledIfSystemProperty(named = "lightningpom.test.mysql.url", matches = ".+")
class MysqlRunningCommandStoreTckTest extends RunningCommandStoreTck {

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
    protected RunningCommandStore freshStore() {
        try (Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement()) {
            statement.execute("DELETE FROM command_running");
        } catch (SQLException e) {
            throw new IllegalStateException("cannot clear command_running", e);
        }
        return new JdbcRunningCommandStore(new JdbcTemplate(dataSource));
    }
}
