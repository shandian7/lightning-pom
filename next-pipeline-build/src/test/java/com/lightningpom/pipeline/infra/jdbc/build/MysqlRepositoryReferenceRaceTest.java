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

import com.lightningpom.core.TenantId;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.build.BuildRepositoryInUseException;
import com.lightningpom.core.build.GitRepository;
import com.lightningpom.core.build.GitRepositoryNotFoundException;
import com.lightningpom.pipeline.core.build.BuildConfig;
import com.lightningpom.platform.infra.jdbc.FlywayMigrator;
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
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * The repository-reference race against MySQL, where the two transactions really do run side by side: the
 * SQLite witness exercises the same interleaving, but its single writer serializes the pair, so only here
 * can the delete's read and the create's insert genuinely overlap. Every round hands one thread the delete
 * and the other the create of the same repository; whichever write loses, the engine refuses it - and the
 * assertion is the one the review asked for: zero configurations naming a repository that is not there.
 */
@EnabledIfSystemProperty(named = "lightningpom.test.mysql.url", matches = ".+")
class MysqlRepositoryReferenceRaceTest {

    private static final Instant AT = Instant.parse("2026-11-14T09:00:00Z");
    private static final TenantId TENANT = TenantId.STANDALONE;

    static HikariDataSource dataSource;
    static JdbcTemplate jdbc;

    @BeforeAll
    static void connect() {
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl(System.getProperty("lightningpom.test.mysql.url"));
        config.setUsername(System.getProperty("lightningpom.test.mysql.username", "root"));
        config.setPassword(System.getProperty("lightningpom.test.mysql.password", ""));
        // Two connections on purpose: the race this class witnesses needs both transactions to be able to
        // hold one at the same time, which the one-writer fixtures cannot offer.
        config.setMaximumPoolSize(2);
        dataSource = new HikariDataSource(config);
        new FlywayMigrator(dataSource);
        jdbc = new JdbcTemplate(dataSource);
    }

    @AfterAll
    static void close() {
        dataSource.close();
    }

    @Test
    void aRepositoryAndItsReferringConfigCannotBothLand(@TempDir Path unused) throws Exception {
        JdbcGitRepositoryStore store = new JdbcGitRepositoryStore(jdbc);
        JdbcBuildConfigStore configs = new JdbcBuildConfigStore(jdbc);
        ExecutorService pool = Executors.newFixedThreadPool(
                2,
                Thread.ofPlatform().name("mysql-repository-reference-race-", 0).factory());
        try {
            for (int round = 0; round < 12; round++) {
                jdbc.update("DELETE FROM build_config");
                jdbc.update("DELETE FROM git_repository");
                GitRepository repository = repository("https://git.example.com/acme/round-" + round + ".git");
                store.create(repository);
                final UUID repositoryId = repository.id();
                final String roundName = "round-" + round;

                CyclicBarrier barrier = new CyclicBarrier(2);
                Future<?> deleter = pool.submit(() -> {
                    barrier.await(5, TimeUnit.SECONDS);
                    try {
                        store.delete(TENANT, repositoryId);
                    } catch (BuildRepositoryInUseException _) {
                        // The configuration landed first; the key held the reference.
                    }
                    return null;
                });
                Future<?> creator = pool.submit(() -> {
                    barrier.await(5, TimeUnit.SECONDS);
                    try {
                        configs.create(config(repositoryId, roundName));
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
                assertEquals(
                        0,
                        dangling,
                        "round " + round + ": whichever write lost the race, the reference it leaves"
                                + " behind has to be answerable by a row that exists");
            }
        } finally {
            pool.shutdownNow();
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
                List.of("target/app.jar", "dist"),
                14,
                AT,
                "owner-1",
                AT,
                "owner-1");
    }
}
