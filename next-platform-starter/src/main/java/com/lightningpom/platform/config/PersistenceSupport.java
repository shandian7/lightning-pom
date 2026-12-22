package com.lightningpom.platform.config;

import javax.sql.DataSource;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

public final class PersistenceSupport {

    private PersistenceSupport() {}

    /**
     * The connection Flyway runs on: the main one unless this deployment named a separate one.
     *
     * <p>A migration URL with no username is refused at startup instead of falling back. The fallback would
     * connect with no user - and a JDBC driver then presents the operating system's login name, which is the
     * misleading {@code Access denied for user '...' (using password: NO)} behind Flyway's unrelated "cannot
     * read database metadata" message - or, worse, with the runtime account's credentials inherited from the
     * main datasource, which is the exact arrangement the two-account split exists to end.
     */
    public static DataSource migrationsThrough(DataSource main, String url, String username, String password) {
        if (url == null || url.isBlank()) {
            return main;
        }
        if (username == null || username.isBlank()) {
            throw new IllegalStateException("lightningpom.db.migration.url is set but "
                    + "lightningpom.db.migration.username is empty; the migration connection never falls back to the "
                    + "main datasource, because that is how the schema gets migrated as the runtime account");
        }
        return new DriverManagerDataSource(url, username, password == null ? "" : password);
    }
}
