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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.build.BuildConfigNameTakenException;
import com.lightningpom.core.build.BuildType;
import com.lightningpom.core.build.GitRepository;
import com.lightningpom.core.build.GitRepositoryNotFoundException;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.security.ResolvedScope;
import com.lightningpom.pipeline.core.build.BuildConfig;
import com.lightningpom.platform.infra.jdbc.SqliteFixture;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The configuration rows, and since V50 the reference they name: the engine refuses a configuration that
 * names no repository row, which is why every case here seeds the parent row first - a fixture that wrote
 * orphaned configurations would now be testing an insert the database refuses.
 */
class JdbcBuildConfigStoreTest {

    private static final Instant AT = Instant.parse("2026-11-14T09:00:00Z");
    private static final TenantId TENANT = TenantId.STANDALONE;

    @Test
    void aConfigRoundTripsWithinItsTenant(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("configs.db"))) {
            JdbcGitRepositoryStore repositories = new JdbcGitRepositoryStore(fixture.jdbc());
            JdbcBuildConfigStore store = new JdbcBuildConfigStore(fixture.jdbc());
            UUID repositoryId = seedRepository(repositories);
            BuildConfig config = config(repositoryId, "widget-main");
            store.create(config);

            BuildConfig read = store.find(TENANT, config.id()).orElseThrow();
            assertEquals("widget-main", read.name());
            assertEquals(repositoryId, read.repositoryId());
            assertEquals("main", read.branch());
            assertEquals(List.of("target/app.jar", "dist"), read.artifactPaths());
            assertEquals(14, read.retentionDays());
            assertEquals(AT, read.createdAt());
            assertEquals(
                    config.id(),
                    store.findByName(TENANT, "widget-main").orElseThrow().id());
            assertEquals(1, store.list(TENANT).size());
            assertEquals(1, store.listByRepository(TENANT, repositoryId).size());
            assertTrue(store.list(new TenantId(UUID.randomUUID())).isEmpty());
        }
    }

    @Test
    void theNewCommitOnlyFlagRoundTripsAndFollowsAnUpdate(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("configs.db"))) {
            JdbcGitRepositoryStore repositories = new JdbcGitRepositoryStore(fixture.jdbc());
            JdbcBuildConfigStore store = new JdbcBuildConfigStore(fixture.jdbc());
            UUID repositoryId = seedRepository(repositories);
            BuildConfig config = new BuildConfig(
                    UUID.randomUUID(),
                    TENANT,
                    "widget-main",
                    repositoryId,
                    "main",
                    "mvn -B package",
                    BuildType.SHELL,
                    null,
                    null,
                    List.of("target/app.jar"),
                    14,
                    AT,
                    "owner-1",
                    AT,
                    "owner-1",
                    null,
                    true);
            store.create(config);

            assertTrue(store.find(TENANT, config.id()).orElseThrow().newCommitOnly(), "the filter is a stored fact");

            BuildConfig edited = new BuildConfig(
                    config.id(),
                    TENANT,
                    "widget-main",
                    repositoryId,
                    "main",
                    "mvn -B package",
                    BuildType.SHELL,
                    null,
                    null,
                    List.of("target/app.jar"),
                    14,
                    AT,
                    "owner-1",
                    AT.plusSeconds(10),
                    "owner-1",
                    null,
                    false);
            assertTrue(store.update(edited, AT));
            assertFalse(
                    store.find(TENANT, config.id()).orElseThrow().newCommitOnly(),
                    "turning the filter off is the same row, not a second configuration");
        }
    }

    @Test
    void aContainerConfigurationKeepsItsTypeAndItsTag(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("configs.db"))) {
            JdbcGitRepositoryStore repositories = new JdbcGitRepositoryStore(fixture.jdbc());
            JdbcBuildConfigStore store = new JdbcBuildConfigStore(fixture.jdbc());
            UUID repositoryId = seedRepository(repositories);
            BuildConfig config = new BuildConfig(
                    UUID.randomUUID(),
                    TENANT,
                    "app-image",
                    repositoryId,
                    "main",
                    null,
                    BuildType.DOCKER,
                    "docker/Dockerfile",
                    "team/app:1.2",
                    List.of("target/app.jar"),
                    14,
                    AT,
                    "owner-1",
                    AT,
                    "owner-1");
            store.create(config);

            BuildConfig read = store.find(TENANT, config.id()).orElseThrow();
            assertEquals(BuildType.DOCKER, read.type());
            assertEquals("docker/Dockerfile", read.dockerfile());
            assertEquals("team/app:1.2", read.imageTag());
            assertEquals("", read.buildCommand(), "the column is NOT NULL; the empty string is the honest value");
        }
    }

    @Test
    void oneNamePerTenantOnly(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("configs.db"))) {
            JdbcGitRepositoryStore repositories = new JdbcGitRepositoryStore(fixture.jdbc());
            JdbcBuildConfigStore store = new JdbcBuildConfigStore(fixture.jdbc());
            UUID repositoryId = seedRepository(repositories);
            store.create(config(repositoryId, "main"));

            assertThrows(BuildConfigNameTakenException.class, () -> store.create(config(repositoryId, "main")));
        }
    }

    @Test
    void anOptimisticUpdateLandsOnceAndThenLoses(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("configs.db"))) {
            JdbcGitRepositoryStore repositories = new JdbcGitRepositoryStore(fixture.jdbc());
            JdbcBuildConfigStore store = new JdbcBuildConfigStore(fixture.jdbc());
            UUID repositoryId = seedRepository(repositories);
            BuildConfig config = config(repositoryId, "main");
            store.create(config);

            BuildConfig edited = new BuildConfig(
                    config.id(),
                    config.tenant(),
                    "widget-main",
                    config.repositoryId(),
                    "release/1.x",
                    config.buildCommand(),
                    config.artifactPaths(),
                    config.retentionDays(),
                    config.createdAt(),
                    config.createdBy(),
                    AT.plusSeconds(60),
                    "operator-2");
            assertTrue(store.update(edited, AT));
            assertEquals(
                    "release/1.x", store.find(TENANT, config.id()).orElseThrow().branch());
            // The same snapshot again: the row has moved on, so the second write is a lost race.
            assertFalse(store.update(edited, AT));
        }
    }

    @Test
    void aDeleteIsHonestAndTheByRepositoryReadFollows(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("configs.db"))) {
            JdbcGitRepositoryStore repositories = new JdbcGitRepositoryStore(fixture.jdbc());
            JdbcBuildConfigStore store = new JdbcBuildConfigStore(fixture.jdbc());
            UUID repositoryId = seedRepository(repositories);
            BuildConfig config = config(repositoryId, "main");
            store.create(config);
            assertEquals(1, store.listByRepository(TENANT, repositoryId).size());

            assertTrue(store.delete(TENANT, config.id()));
            assertFalse(store.delete(TENANT, config.id()));
            assertTrue(store.listByRepository(TENANT, repositoryId).isEmpty());
        }
    }

    /**
     * The engine half of the reference (V50): a configuration that names no repository row cannot land.
     * The use case's existence check answers this first on the calm path; this is the same refusal from
     * the layer that cannot race, translated by the store into the words that check would have used.
     */
    @Test
    void aConfigNamingNoRepositoryRowIsRefusedByTheEngine(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("configs.db"))) {
            JdbcGitRepositoryStore repositories = new JdbcGitRepositoryStore(fixture.jdbc());
            JdbcBuildConfigStore store = new JdbcBuildConfigStore(fixture.jdbc());
            UUID repositoryId = seedRepository(repositories);
            UUID gone = UUID.randomUUID();

            assertThrows(GitRepositoryNotFoundException.class, () -> store.create(config(gone, "orphan")));

            // The update path re-points the row, so it races the repository's delete the same way.
            BuildConfig config = config(repositoryId, "main");
            store.create(config);
            BuildConfig repointed = new BuildConfig(
                    config.id(),
                    config.tenant(),
                    config.name(),
                    gone,
                    config.branch(),
                    config.buildCommand(),
                    config.artifactPaths(),
                    config.retentionDays(),
                    config.createdAt(),
                    config.createdBy(),
                    AT.plusSeconds(60),
                    config.updatedBy());
            assertThrows(GitRepositoryNotFoundException.class, () -> store.update(repointed, AT));
        }
    }

    @Test
    void thePageIsScopedToTheCallersRows(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("configs.db"))) {
            JdbcGitRepositoryStore repositories = new JdbcGitRepositoryStore(fixture.jdbc());
            JdbcBuildConfigStore configs = new JdbcBuildConfigStore(fixture.jdbc());
            UUID repositoryId = seedRepository(repositories);
            configs.create(config(repositoryId, "widget-main"));
            configs.create(config(repositoryId, "widget-release"));

            var page = configs.page(TENANT, ResolvedScope.all(), "owner-1", null, PageRequest.of(1, 20));
            assertEquals(2, page.records().size());
            assertEquals(2, page.total());
            assertTrue(configs.page(TENANT, ResolvedScope.empty(), "owner-1", null, PageRequest.of(1, 20))
                    .records()
                    .isEmpty());
        }
    }

    private static UUID seedRepository(JdbcGitRepositoryStore repositories) {
        GitRepository repository = new GitRepository(
                UUID.randomUUID(),
                TENANT,
                "https://git.example.com/acme/widget.git",
                "ops",
                new SealedSecret("sealed-1", 1),
                "owner-1",
                AT);
        repositories.create(repository);
        return repository.id();
    }

    private static BuildConfig config(UUID repositoryId, String name) {
        return new BuildConfig(
                UUID.randomUUID(),
                TENANT,
                name,
                repositoryId,
                "main",
                "mvn -B package",
                List.of("target/app.jar", "dist"),
                14,
                AT,
                "owner-1",
                AT,
                "owner-1");
    }
}
