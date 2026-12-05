package com.lightningpom.infra.jdbc;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Map;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;

/**
 * Applies the baseline migrations before anything can touch the schema.
 *
 * <p>The vendor directory is chosen from the connection metadata rather than Flyway's vendor
 * placeholder: the placeholder was observed to resolve to nothing and report only through Flyway's
 * own logging, which means a build without a logging binding fails later with "no such table"
 * somewhere far from the cause. Naming the directory here makes an unsupported database a startup
 * error instead of a runtime surprise.
 *
 * <p>MySQL 26 turned LAST_VALUE into a reserved word. V74 keeps the column name for every database
 * that already applied it, and uses the quote placeholder so only servers that need it get the
 * quoted form; an older server resolves the placeholder to nothing and its V74 checksum is unchanged.
 * PostgreSQL quotes identifiers with {@code "} rather than MySQL's backtick, so the placeholder
 * resolves per vendor rather than being hard-coded to either engine.
 */
public final class FlywayMigrator {

    public FlywayMigrator(DataSource dataSource) {
        Flyway.configure()
                .dataSource(dataSource)
                .locations("classpath:db/migration/"
                        + DatabaseVendor.of(dataSource).name().toLowerCase())
                .placeholders(Map.of("quote", quoteFor(dataSource)))
                .load()
                .migrate();
    }

    private static String quoteFor(DataSource dataSource) {
        try (Connection connection = dataSource.getConnection()) {
            String product = connection.getMetaData().getDatabaseProductName();
            if (product.equalsIgnoreCase("postgresql")) {
                return "\"";
            }
            if (product.equalsIgnoreCase("mysql") && connection.getMetaData().getDatabaseMajorVersion() >= 26) {
                return "\u0060";
            }
            return "";
        } catch (SQLException e) {
            throw new IllegalStateException("cannot read the database version", e);
        }
    }
}
