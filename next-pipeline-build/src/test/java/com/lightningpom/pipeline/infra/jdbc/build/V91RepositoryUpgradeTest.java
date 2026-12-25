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
package com.lightningpom.pipeline.infra.jdbc.build;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.UUID;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.sqlite.SQLiteDataSource;

/**
 * The upgrade shape V91 actually has to survive: a V90 database that already holds a repository and a build
 * configuration pointing at it, migrated with SQLite foreign keys enabled. A rebuild that forgot the child's
 * declared reference, or that let ALTER TABLE rewrite it to the temporary name, would show up here.
 */
class V91RepositoryUpgradeTest {

    @Test
    void aV90RowAndItsReferringConfigKeepPointingAtTheRebuiltTable(@TempDir Path dir) throws Exception {
        SQLiteDataSource dataSource = new SQLiteDataSource();
        dataSource.setUrl("jdbc:sqlite:" + dir.resolve("upgrade.db").toAbsolutePath());
        migrate(dataSource, "90", null);

        String repositoryId = UUID.randomUUID().toString();
        String configId = UUID.randomUUID().toString();
        try (Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement()) {
            statement.execute("INSERT INTO git_repository (tenant_id, id, url, username, secret_ciphertext,"
                    + " key_version, created_by, created_at_epoch_millis) VALUES"
                    + " ('standalone', '" + repositoryId + "', 'https://git.example.com/acme.git', 'ops',"
                    + " 'sealed', 1, 'owner-1', 1)");
            statement.execute("INSERT INTO build_config (tenant_id, id, name, repository_id, branch,"
                    + " build_command, artifact_paths, retention_days, created_at_epoch_millis, created_by,"
                    + " updated_at_epoch_millis, updated_by) VALUES"
                    + " ('standalone', '" + configId + "', 'old-build', '" + repositoryId + "', 'main',"
                    + " 'mvn package', 'target/app.jar', 14, 1, 'owner-1', 1, 'owner-1')");
        }

        migrate(dataSource, "latest", "PRAGMA foreign_keys=ON");

        try (Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement()) {
            try (ResultSet row = statement.executeQuery(
                    "SELECT kind, url, svn_url FROM git_repository WHERE id = '" + repositoryId + "'")) {
                assertTrue(row.next());
                assertEquals("GIT", row.getString("kind"));
                assertEquals("https://git.example.com/acme.git", row.getString("url"));
                assertNull(row.getString("svn_url"));
            }
            try (ResultSet foreignKeys = statement.executeQuery("PRAGMA foreign_key_list(build_config)")) {
                boolean namesRepository = false;
                while (foreignKeys.next()) {
                    namesRepository |= "git_repository".equals(foreignKeys.getString("table"));
                }
                assertTrue(namesRepository, "the rebuilt table is still the child's declared parent");
            }
            try (ResultSet trigger =
                    statement.executeQuery("SELECT name FROM sqlite_master WHERE type = 'trigger' AND name ="
                            + " 'trg_git_repository_config_delete'")) {
                assertTrue(trigger.next(), "the delete-side trigger survived the rebuild");
            }
        }
    }

    private static void migrate(DataSource dataSource, String target, String initSql) {
        var configuration = Flyway.configure().dataSource(dataSource).locations("classpath:db/migration/sqlite");
        configuration.target("latest".equals(target) ? MigrationVersion.LATEST : MigrationVersion.fromVersion(target));
        if (initSql != null) {
            configuration.initSql(initSql);
        }
        configuration.load().migrate();
    }
}
