package com.lightningpom.pipeline.infra.jdbc.build;

import com.lightningpom.pipeline.core.build.BuildReleaseStore;
import com.lightningpom.pipeline.tck.BuildReleaseStoreTck;
import com.lightningpom.platform.infra.jdbc.FlywayMigrator;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** The release batch suite against InnoDB: the cancel compare-and-set and history ordering under the cluster engine. */
@EnabledIfSystemProperty(named = "lightningpom.test.mysql.url", matches = ".+")
class MysqlBuildReleaseStoreTckTest extends BuildReleaseStoreTck {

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
        BuildReleaseTckSeed.cleanup(new JdbcTemplate(dataSource));
        dataSource.close();
    }

    @Override
    protected Fixture freshFixture() {
        try (Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement()) {
            statement.execute("DELETE FROM build_release");
            statement.execute("DELETE FROM build_release_batch");
        } catch (SQLException e) {
            throw new IllegalStateException("cannot clear the release tables", e);
        }
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        UUID[] ids = BuildReleaseTckSeed.seed(jdbc, TENANT, BASE_INSTANT);
        BuildReleaseStore store =
                new JdbcBuildReleaseStore(jdbc, new TransactionTemplate(new DataSourceTransactionManager(dataSource)));
        return new Fixture(store, ids[0], ids[1]);
    }
}
