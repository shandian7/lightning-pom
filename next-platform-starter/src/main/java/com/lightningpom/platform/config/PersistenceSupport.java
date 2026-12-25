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
