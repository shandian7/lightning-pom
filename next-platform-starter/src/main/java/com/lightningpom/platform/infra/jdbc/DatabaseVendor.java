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

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Locale;
import javax.sql.DataSource;

/**
 * The databases this project supports, taken from the connection rather than from a property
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
    MYSQL,
    POSTGRESQL;

    public static DatabaseVendor of(DataSource dataSource) {
        try (Connection connection = dataSource.getConnection()) {
            String product = connection.getMetaData().getDatabaseProductName().toLowerCase(Locale.ROOT);
            return switch (product) {
                case "sqlite" -> SQLITE;
                case "mysql" -> MYSQL;
                case "postgresql" -> POSTGRESQL;
                default ->
                    throw new IllegalStateException("unsupported database '" + product
                            + "'; only sqlite (standalone), mysql and postgresql are supported");
            };
        } catch (SQLException e) {
            throw new IllegalStateException("cannot read database metadata to identify the vendor", e);
        }
    }
}
