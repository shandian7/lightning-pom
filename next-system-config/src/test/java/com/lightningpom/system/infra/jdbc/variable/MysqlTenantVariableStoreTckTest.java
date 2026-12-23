package com.lightningpom.system.infra.jdbc.variable;

import com.lightningpom.core.variable.TenantVariableStore;
import com.lightningpom.platform.infra.jdbc.FlywayMigrator;
import com.lightningpom.system.tck.TenantVariableStoreTck;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.jdbc.core.JdbcTemplate;

/** The tenant variable suite against InnoDB: the replace-keeps-createdAt upsert under the cluster engine. */
@EnabledIfSystemProperty(named = "lightningpom.test.mysql.url", matches = ".+")
class MysqlTenantVariableStoreTckTest extends TenantVariableStoreTck {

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
    protected TenantVariableStore freshStore() {
        try (Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement()) {
            statement.execute("DELETE FROM tenant_variable");
        } catch (SQLException e) {
            throw new IllegalStateException("cannot clear tenant_variable", e);
        }
        return new JdbcTenantVariableStore(new JdbcTemplate(dataSource));
    }
}
