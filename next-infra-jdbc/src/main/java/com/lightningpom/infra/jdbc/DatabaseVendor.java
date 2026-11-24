package com.lightningpom.infra.jdbc;

import java.sql.Connection;
import java.sql.SQLException;
import javax.sql.DataSource;

/**
 * The two databases this project supports, taken from the connection rather than from a property
 * someone has to keep in step with the URL.
 *
 * <p>Vendor branching is deliberately rare: the migration tree selection ({@code FlywayMigrator}) and three
 * upsert statements whose syntax differs between the engines — the audit chain head allocation
 * ({@code JdbcAuditRecorder}), the service runtime reconciliation ({@code JdbcServiceRuntimeStore}) and the
 * metric history rollup ({@code JdbcMetricHistoryStore}). Anything beyond that is a dialect layer, which is
 * what pinned LightningPom's H2 upgrade and spread database branching through 31 classes.
 */
public enum DatabaseVendor {
    SQLITE,
    MYSQL;

    public static DatabaseVendor of(DataSource dataSource) {
        try (Connection connection = dataSource.getConnection()) {
            String product = connection.getMetaData().getDatabaseProductName().toLowerCase();
            return switch (product) {
                case "sqlite" -> SQLITE;
                case "mysql" -> MYSQL;
                default ->
                    throw new IllegalStateException("unsupported database '" + product
                            + "'; only sqlite (standalone) and mysql (cluster) are supported");
            };
        } catch (SQLException e) {
            throw new IllegalStateException("cannot read database metadata to identify the vendor", e);
        }
    }
}
