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
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.build.BuildRepositoryInUseException;
import com.lightningpom.core.build.GitRepository;
import com.lightningpom.core.build.GitRepositoryNotFoundException;
import com.lightningpom.pipeline.core.build.BuildConfig;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * The same reference race as {@link MysqlRepositoryReferenceRaceTest}, on the standalone database.
 *
 * <p>On SQLite this is a witness, not a race: one writer serializes the pair, so the two transactions
 * cannot actually overlap here. What it still proves is the part that does not need concurrency - the
 * trigger and the declared key both refuse an orphaned reference whatever order the serial pair lands in,
 * and the loser of the interleaving surfaces as the exception the use case words. The MySQL class keeps
 * the only reading where the delete's read and the create's insert genuinely overlap; this one makes the
 * invariant part of the default gates instead of an opt-in run against a server.
 */
class SqliteRepositoryReferenceRaceTest {

    private static final Instant AT = Instant.parse("2026-12-02T09:00:00Z");
    private static final TenantId TENANT = TenantId.STANDALONE;

    @Test
    void noConfigurationIsLeftNamingARepositoryThatIsNotThere(@TempDir Path dir) throws Exception {
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl("jdbc:sqlite:" + dir.resolve("reference-race.db") + "?busy_timeout=5000");
        config.setMaximumPoolSize(2);
        try (HikariDataSource dataSource = new HikariDataSource(config)) {
            JdbcTemplate jdbc = migrate(dataSource);
            JdbcGitRepositoryStore store = new JdbcGitRepositoryStore(jdbc);
            JdbcBuildConfigStore configs = new JdbcBuildConfigStore(jdbc);
            ExecutorService pool = Executors.newFixedThreadPool(
                    2,
                    Thread.ofPlatform()
                            .name("sqlite-repository-reference-race-", 0)
                            .factory());
            try {
                for (int round = 0; round < 8; round++) {
                    jdbc.update("DELETE FROM build_config");
                    jdbc.update("DELETE FROM git_repository");
                    final int name = round;
                    final GitRepository roundRepository =
                            repository("https://git.example.com/acme/sqlite-round-" + name + ".git");
                    store.create(roundRepository);

                    CyclicBarrier barrier = new CyclicBarrier(2);
                    Future<?> deleter = pool.submit(() -> {
                        await(barrier);
                        try {
                            store.delete(TENANT, roundRepository.id());
                        } catch (BuildRepositoryInUseException _) {
                            // The configuration landed first; the in-use rule refused the delete.
                        }
                        return null;
                    });
                    Future<?> creator = pool.submit(() -> {
                        await(barrier);
                        try {
                            configs.create(config(roundRepository.id(), "r" + name));
                        } catch (GitRepositoryNotFoundException _) {
                            // The delete landed first; the key refused the orphaned reference.
                        }
                        return null;
                    });
                    deleter.get(5, TimeUnit.SECONDS);
                    creator.get(5, TimeUnit.SECONDS);

                    Integer dangling = jdbc.queryForObject(
                            "SELECT COUNT(*) FROM build_config WHERE repository_id NOT IN"
                                    + " (SELECT id FROM git_repository)",
                            Integer.class);
                    assertEquals(0, dangling, "round " + round + ": an orphaned reference survived");
                }
            } finally {
                pool.shutdownNow();
            }
        }
    }

    /** The friendly wording too: a referring configuration refuses the delete by name, not by surprise. */
    @Test
    void aReferringConfigurationRefusesTheDeleteByTheInUseRule(@TempDir Path dir) throws Exception {
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl("jdbc:sqlite:" + dir.resolve("reference-wording.db") + "?busy_timeout=5000");
        try (HikariDataSource dataSource = new HikariDataSource(config)) {
            JdbcTemplate jdbc = migrate(dataSource);
            JdbcGitRepositoryStore store = new JdbcGitRepositoryStore(jdbc);
            JdbcBuildConfigStore configs = new JdbcBuildConfigStore(jdbc);
            GitRepository repository = repository("https://git.example.com/acme/wording.git");
            store.create(repository);
            configs.create(config(repository.id(), "wording"));

            assertThrows(BuildRepositoryInUseException.class, () -> store.delete(TENANT, repository.id()));
        }
    }

    private static JdbcTemplate migrate(HikariDataSource dataSource) {
        new com.lightningpom.platform.infra.jdbc.FlywayMigrator(dataSource);
        return new JdbcTemplate(dataSource);
    }

    private static void await(CyclicBarrier barrier) {
        try {
            barrier.await(5, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static GitRepository repository(String url) {
        return new GitRepository(UUID.randomUUID(), TENANT, url, "ops", new SealedSecret("sealed-1", 1), "owner-1", AT);
    }

    private static BuildConfig config(UUID repositoryId, String name) {
        return new BuildConfig(
                UUID.randomUUID(),
                TENANT,
                name,
                repositoryId,
                "main",
                "mvn -B package",
                List.of("target/app.jar"),
                14,
                AT,
                "owner-1",
                AT,
                "owner-1");
    }
}
