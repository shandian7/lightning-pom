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
package com.lightningpom.platform.infra.jdbc;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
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
        DatabaseVendor vendor = DatabaseVendor.of(dataSource);
        Flyway.configure()
                .dataSource(vendor == DatabaseVendor.SQLITE ? sqliteMigrationDataSource(dataSource) : dataSource)
                .locations("classpath:db/migration/" + vendor.name().toLowerCase(Locale.ROOT))
                .placeholders(Map.of("quote", quoteFor(dataSource)))
                .load()
                .migrate();
    }

    /**
     * SQLite 3.26+ rewrites foreign-key references when a table is renamed, and with foreign_keys on it does
     * so even with legacy_alter_table. The SQLite migrations rebuild tables by renaming the old shape aside and
     * creating the new shape under the original name; without scoping these pragmas, every child table whose
     * reference is not rebuilt in the same script would keep pointing at the temporary name. Migrations get
     * foreign_keys off and legacy_alter_table on, matching SQLite's documented table-rebuild procedure, and
     * each connection's previous settings are restored before it returns to the pool.
     */
    private static DataSource sqliteMigrationDataSource(DataSource delegate) {
        return (DataSource) Proxy.newProxyInstance(
                DataSource.class.getClassLoader(), new Class<?>[] {DataSource.class}, (proxy, method, args) -> {
                    try {
                        Object result = method.invoke(delegate, args);
                        if (method.getName().equals("getConnection")) {
                            return sqliteMigrationConnection((Connection) result);
                        }
                        return result;
                    } catch (InvocationTargetException failure) {
                        throw failure.getCause();
                    }
                });
    }

    private static Connection sqliteMigrationConnection(Connection delegate) throws SQLException {
        SqlitePragmas pragmas;
        try (Statement statement = delegate.createStatement()) {
            pragmas = SqlitePragmas.read(statement);
            pragmas.applyForMigration(statement);
        }
        AtomicBoolean closed = new AtomicBoolean();
        return (Connection) Proxy.newProxyInstance(
                Connection.class.getClassLoader(), new Class<?>[] {Connection.class}, (proxy, method, args) -> {
                    if (method.getName().equals("close") && (args == null || args.length == 0)) {
                        return closeMigrated(delegate, pragmas, closed);
                    }
                    try {
                        return method.invoke(delegate, args);
                    } catch (InvocationTargetException invocationFailure) {
                        throw invocationFailure.getCause();
                    }
                });
    }

    private static Object closeMigrated(Connection delegate, SqlitePragmas pragmas, AtomicBoolean closed)
            throws SQLException {
        if (!closed.compareAndSet(false, true)) {
            return null;
        }
        SQLException failure = null;
        try (Statement statement = delegate.createStatement()) {
            pragmas.restore(statement);
        } catch (SQLException restoreFailure) {
            failure = restoreFailure;
        }
        try {
            delegate.close();
        } catch (SQLException closeFailure) {
            if (failure == null) {
                failure = closeFailure;
            } else {
                failure.addSuppressed(closeFailure);
            }
        }
        if (failure != null) {
            throw failure;
        }
        return null;
    }

    /** The connection's SQLite pragmas before a migration, restored before the connection goes back to the pool. */
    private record SqlitePragmas(boolean foreignKeys, boolean legacyAlterTable) {

        static SqlitePragmas read(Statement statement) throws SQLException {
            boolean foreignKeys;
            try (ResultSet row = statement.executeQuery("PRAGMA foreign_keys")) {
                foreignKeys = row.next() && row.getInt(1) != 0;
            }
            boolean legacyAlterTable;
            try (ResultSet row = statement.executeQuery("PRAGMA legacy_alter_table")) {
                legacyAlterTable = row.next() && row.getInt(1) != 0;
            }
            return new SqlitePragmas(foreignKeys, legacyAlterTable);
        }

        void applyForMigration(Statement statement) throws SQLException {
            statement.execute("PRAGMA foreign_keys = OFF");
            statement.execute("PRAGMA legacy_alter_table = ON");
        }

        void restore(Statement statement) throws SQLException {
            if (legacyAlterTable) {
                statement.execute("PRAGMA legacy_alter_table = ON");
            } else {
                statement.execute("PRAGMA legacy_alter_table = OFF");
            }
            if (foreignKeys) {
                statement.execute("PRAGMA foreign_keys = ON");
            } else {
                statement.execute("PRAGMA foreign_keys = OFF");
            }
        }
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
