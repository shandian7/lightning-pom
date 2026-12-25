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
package com.lightningpom.gateway.controlplane;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * The assembled application, started with the two connections a privileged deployment runs on: the runtime
 * account serves every store, and a separate account the schema owner reserved for migrations brings the schema
 * into being.
 *
 * <p>The main connection is deliberately left schema-less here. That is not a deployment anybody should run —
 * it is the only arrangement in which the assertion has one reading: whichever file holds the tables is the one
 * Flyway actually talked to, and the file without them proves the runtime connection was not the migration
 * path. Whether the app can then serve from the main schema is every other test's business; the cluster build
 * already migrates single-connection deployments through {@code ClusterAssemblyTest}.
 *
 * <p>SQLite carries this because the wiring claim is about which datasource the migrator received, not about
 * MySQL's catalogs; the two-account refusal on a real server is measured separately, against the deployment
 * script, and recorded in the handoff.
 */
@ActiveProfiles("cluster")
@Tag("cluster-delivery")
@SpringBootTest
class SplitMigrationConnectionAssemblyTest {

    private static final Path MAIN = Path.of("target", "migration-split-main-" + UUID.randomUUID() + ".db");
    private static final Path OWNER = Path.of("target", "migration-split-owner-" + UUID.randomUUID() + ".db");

    @DynamicPropertySource
    static void connections(DynamicPropertyRegistry registry) {
        // The cluster profile requires a deployment to state its anchoring decision out loud; this scenario is
        // about which connection Flyway talked to, so the decision is made explicit rather than left open.
        registry.add("lightningpom.audit.anchoring", () -> "explicitly-disabled");
        registry.add("lightningpom.internal.token", () -> "cluster-test-token");
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + MAIN);
        registry.add("spring.datasource.driver-class-name", () -> "org.sqlite.JDBC");
        registry.add("lightningpom.db.migration.url", () -> "jdbc:sqlite:" + OWNER);
        registry.add("lightningpom.db.migration.username", () -> "lightningpom_migrate");
        registry.add("lightningpom.db.migration.password", () -> "migrate-secret");
        // The cluster delivery's Spring Session store shares the runtime datasource, and this test's runtime
        // datasource is deliberately schema-less - the assertion below is that no migration ran through it. The
        // store's expiry cleanup would then query a table this test exists to keep absent, once a minute, and log
        // the failure; disabling the cron here keeps the scenario about which connection Flyway talked to. The
        // store's own behaviour on a migrated schema is ClusterSessionStoreTest's business.
        registry.add("spring.session.jdbc.cleanup-cron", () -> "-");
        // This scenario's runtime datasource must stay schema-less; the RBAC bootstrap is a runtime-schema
        // reader and would turn that deliberate absence into a startup failure unrelated to the claim.
        registry.add("lightningpom.rbac.bootstrap", () -> "false");
        // The pipeline executor is the other runtime-schema reader: its startup pass asks for active runs and
        // due notifications, tables this test exists to keep absent. Switching the feature off keeps the
        // scenario about which connection Flyway talked to, the same reason the RBAC bootstrap is off above.
        registry.add("lightningpom.pipeline.enabled", () -> "false");
    }

    @Test
    void theSchemaIsCreatedThroughTheMigrationConnectionAndNotThroughTheRuntimeOne() throws SQLException {
        assertThat(tables(MAIN))
                .as("the runtime connection was asked to migrate as well: the two-account deployment would "
                        + "then need the DDL grants its runtime account is deliberately denied")
                .isEmpty();
        assertThat(tables(OWNER))
                .as("Flyway did not run on the connection the deployment named for it")
                .contains("flyway_schema_history", "app_user", "audit_event", "chain_head");
    }

    private static Set<String> tables(Path database) throws SQLException {
        Set<String> tables = new TreeSet<>();
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + database);
                PreparedStatement statement = connection.prepareStatement(
                        "SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%'");
                ResultSet rows = statement.executeQuery()) {
            while (rows.next()) {
                tables.add(rows.getString(1));
            }
        }
        return tables;
    }
}
