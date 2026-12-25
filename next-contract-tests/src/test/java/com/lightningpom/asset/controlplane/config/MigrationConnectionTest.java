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
package com.lightningpom.asset.controlplane.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.lightningpom.platform.config.PersistenceSupport;
import com.lightningpom.platform.config.PlatformStarterPersistenceConfiguration;
import java.nio.file.Path;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * Which connection the schema is migrated through, decided from three properties nobody can see in a running
 * deployment.
 *
 * <p>The case worth the most here is the refusal. A migration URL with no username is the shape an operator
 * reaches by copying half of a two-account setup, and both ways of "helpfully" continuing are wrong: connect
 * with no user and the driver presents the operating system's login name (the misleading
 * {@code Access denied ... (using password: NO)} that shows up behind an unrelated Flyway message), or fall
 * back to the main datasource's account and the migrations run as the runtime role — the arrangement
 * {@code db/deploy/mysql-privileges.sql} exists to end.
 */
class MigrationConnectionTest {

    @TempDir
    Path directory;

    @Test
    void aBlankUrlKeepsTheMainConnection() {
        DataSource main = new DriverManagerDataSource("jdbc:sqlite:" + directory.resolve("main.db"));

        assertThat(PersistenceSupport.migrationsThrough(main, "", "", ""))
                .as("an unset migration URL is the single-connection deployment, and has to be the very same "
                        + "datasource the stores use rather than an equivalent one")
                .isSameAs(main);
        assertThat(PersistenceSupport.migrationsThrough(main, null, null, null)).isSameAs(main);
    }

    @Test
    void aMigrationUrlWithoutAUsernameIsRefusedNamingBothProperties() {
        DataSource main = new DriverManagerDataSource("jdbc:sqlite:" + directory.resolve("main.db"));

        assertThatThrownBy(() -> PersistenceSupport.migrationsThrough(
                        main, "jdbc:mysql://db.example:3306/lightningpom", "  ", "secret"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("lightningpom.db.migration.url")
                .hasMessageContaining("lightningpom.db.migration.username");
    }

    @Test
    void aMigrationUrlWithCredentialsBecomesItsOwnConnection() {
        DataSource main = new DriverManagerDataSource("jdbc:sqlite:" + directory.resolve("main.db"));

        DataSource migration = PersistenceSupport.migrationsThrough(
                main, "jdbc:mysql://db.example:3306/lightningpom", "lightningpom_migrate", "migrate-secret");

        assertThat(migration).isNotSameAs(main);
        assertThat(migration).isInstanceOf(DriverManagerDataSource.class);
        DriverManagerDataSource pointed = (DriverManagerDataSource) migration;
        assertThat(pointed.getUrl()).isEqualTo("jdbc:mysql://db.example:3306/lightningpom");
        assertThat(pointed.getUsername()).isEqualTo("lightningpom_migrate");
        assertThat(pointed.getPassword()).isEqualTo("migrate-secret");
    }

    /**
     * An empty password is a password the operator set to empty, not a missing one: the migration account is
     * named, and the connection is attempted with what was given rather than silently carrying the main
     * account's secret.
     */
    @Test
    void anEmptyPasswordIsPassedAsEmptyRatherThanInvented() {
        DataSource main = new DriverManagerDataSource("jdbc:sqlite:" + directory.resolve("main.db"));

        DataSource migration = PersistenceSupport.migrationsThrough(
                main, "jdbc:mysql://db.example:3306/lightningpom", "lightningpom_migrate", null);

        assertThat(((DriverManagerDataSource) migration).getPassword()).isEmpty();
    }

    /**
     * The refusal is a startup failure, not a first-request failure: the bean graph never exists without a
     * schema it can trust, and an operator reading the log gets the property name rather than Flyway's
     * downstream complaint about being unable to read database metadata.
     */
    @Test
    void aMigrationUrlWithoutAUsernameFailsTheContextWhileItIsBeingCreated() {
        DataSource main = new DriverManagerDataSource("jdbc:sqlite:" + directory.resolve("main.db"));

        new ApplicationContextRunner()
                .withUserConfiguration(PlatformStarterPersistenceConfiguration.class)
                .withBean(DataSource.class, () -> main)
                .withBean(PlatformTransactionManager.class, () -> new DataSourceTransactionManager(main))
                .withPropertyValues(
                        "lightningpom.db.migration.url=jdbc:sqlite:" + directory.resolve("owner.db"),
                        "lightningpom.db.migration.username=")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasRootCauseInstanceOf(IllegalStateException.class)
                            .hasStackTraceContaining("lightningpom.db.migration.username");
                });
    }
}
