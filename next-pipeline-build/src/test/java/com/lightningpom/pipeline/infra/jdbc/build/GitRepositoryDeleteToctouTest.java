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
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.build.BuildRepositoryInUseException;
import com.lightningpom.core.build.GitRepository;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.pipeline.core.build.BuildConfig;
import com.lightningpom.pipeline.core.usecase.DeleteGitRepositoryUseCase;
import com.lightningpom.platform.infra.jdbc.DatabaseVendor;
import com.lightningpom.platform.infra.jdbc.FlywayMigrator;
import com.lightningpom.platform.infra.jdbc.audit.JdbcAuditRecorder;
import com.lightningpom.platform.infra.jdbc.tx.SpringUnitOfWork;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * The window {@code DeleteGitRepositoryUseCase} leaves open, closed by the engine rather than by timing.
 *
 * <p>The use case reads the referring configurations <em>before</em> it opens the transaction that deletes the
 * row. That read answers the calm path; between it and the delete, another caller can create a configuration
 * that names the repository. The existing SQLite witness fires both calls at once and lets the scheduler decide
 * the order, which means it never knows whether the window was actually entered - and the MySQL class that does
 * enter it needs a server. This class enters the window on purpose: a {@link UnitOfWork} decorator commits the
 * referring configuration at the transaction boundary, which is exactly the instant between the pre-check and
 * the delete, and the assertion is the same one the review asked for - the row stays, the reference stays
 * answerable, and the refusal is the use case's own conflict rather than a dangling row.
 *
 * <p>The second case is the other half of the same window, without the decorator's help: a writer that has
 * inserted the configuration but not committed holds the database's write lock while the delete arrives. The
 * delete waits, the writer commits, and the engine refuses. That is a genuine overlap - two transactions in
 * flight at the same time - on the standalone database, which is what the backlog asked for when it said the
 * SQLite witness never proved the overlap.
 */
class GitRepositoryDeleteToctouTest {

    private static final Instant AT = Instant.parse("2026-12-03T00:00:00Z");
    private static final TenantId TENANT = TenantId.STANDALONE;

    /**
     * The pre-check passed, then a configuration lands at the transaction boundary. Without the engine's
     * refusal this delete would orphan it: the row is gone and the configuration names nothing.
     */
    @Test
    void aConfigurationThatLandsBetweenTheCheckAndTheDeleteStillRefusesIt(@TempDir Path dir) throws Exception {
        try (HikariDataSource dataSource = pool(dir.resolve("toctou-boundary.db"), 2)) {
            JdbcTemplate jdbc = migrate(dataSource);
            Fixture fixture = new Fixture(dataSource, jdbc);
            GitRepository repository = fixture.repository();
            Principal owner = fixture.owner(repository);

            AtomicBoolean landed = new AtomicBoolean();
            DeleteGitRepositoryUseCase useCase = new DeleteGitRepositoryUseCase(
                    fixture.repositories,
                    fixture.configs,
                    fixture.audit,
                    new Interleaving(new SpringUnitOfWork(fixture.transactions), () -> {
                        // The window: the pre-check has already read zero configurations for this repository.
                        fixture.configs.create(fixture.config(repository.id(), "arrived-in-the-window"));
                        landed.set(true);
                    }));

            assertThrows(
                    BuildRepositoryInUseException.class,
                    () -> useCase.delete(owner, TENANT, repository.id(), AT),
                    "the delete went through while a configuration named the repository");

            assertTrue(landed.get(), "the interleaving never happened - the window was not entered");
            assertEquals(
                    1,
                    count(
                            jdbc,
                            "SELECT COUNT(*) FROM git_repository WHERE id = ?",
                            repository.id().toString()),
                    "the repository has to survive a refused delete");
            assertEquals(
                    1,
                    count(
                            jdbc,
                            "SELECT COUNT(*) FROM build_config WHERE repository_id = ?",
                            repository.id().toString()),
                    "the configuration that landed in the window has to survive with its repository");
        }
    }

    /**
     * No decorator here: a second transaction inserts the configuration and holds it uncommitted while the
     * delete arrives. The delete waits for the write lock, the writer commits, and what the engine then sees is
     * a referring row - so the refusal is decided by the data, not by who got there first.
     */
    @Test
    void aDeleteThatArrivesWhileTheReferenceIsUncommittedIsRefused(@TempDir Path dir) throws Exception {
        try (HikariDataSource dataSource = pool(dir.resolve("toctou-in-flight.db"), 3)) {
            JdbcTemplate jdbc = migrate(dataSource);
            Fixture fixture = new Fixture(dataSource, jdbc);
            GitRepository repository = fixture.repository();
            Principal owner = fixture.owner(repository);

            CountDownLatch inserted = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            Thread writer = Thread.ofPlatform().name("uncommitted-reference", 0).start(() -> {
                UnitOfWork transaction = new SpringUnitOfWork(fixture.transactions);
                transaction.run(() -> {
                    fixture.configs.create(fixture.config(repository.id(), "still-in-flight"));
                    inserted.countDown();
                    await(release);
                    return null;
                });
            });
            assertTrue(inserted.await(5, TimeUnit.SECONDS), "the writer never inserted the reference");

            Thread commit = Thread.ofPlatform().name("commit-the-reference", 0).start(() -> {
                sleep(200);
                release.countDown();
            });

            assertThrows(
                    BuildRepositoryInUseException.class,
                    () -> fixture.repositories.delete(TENANT, repository.id()),
                    "a delete that arrived while the reference was uncommitted was allowed through");
            commit.join(TimeUnit.SECONDS.toMillis(5));
            writer.join(TimeUnit.SECONDS.toMillis(5));

            assertEquals(
                    1,
                    count(
                            jdbc,
                            "SELECT COUNT(*) FROM git_repository WHERE id = ?",
                            repository.id().toString()),
                    "the repository is still named by a configuration, so it has to be there");
            assertEquals(
                    0,
                    count(
                            jdbc,
                            "SELECT COUNT(*) FROM build_config WHERE repository_id NOT IN"
                                    + " (SELECT id FROM git_repository)"),
                    "the refused delete left an orphaned reference");
        }
    }

    /** Everything a case needs, built once so the two cases differ only in how the window is entered. */
    private static final class Fixture {

        final JdbcGitRepositoryStore repositories;
        final JdbcBuildConfigStore configs;
        final JdbcAuditRecorder audit;
        final PlatformTransactionManager transactions;

        Fixture(HikariDataSource dataSource, JdbcTemplate jdbc) {
            this.repositories = new JdbcGitRepositoryStore(jdbc);
            this.configs = new JdbcBuildConfigStore(jdbc);
            this.audit = new JdbcAuditRecorder(jdbc, DatabaseVendor.SQLITE);
            this.transactions = new DataSourceTransactionManager(dataSource);
        }

        GitRepository repository() {
            GitRepository repository = new GitRepository(
                    UUID.randomUUID(),
                    TENANT,
                    "https://git.example.com/acme/toctou-" + UUID.randomUUID() + ".git",
                    "ops",
                    new SealedSecret("sealed-1", 1),
                    OWNER_ID,
                    AT);
            repositories.create(repository);
            return repository;
        }

        Principal owner(GitRepository repository) {
            return new Principal(repository.createdBy(), TENANT, Set.of(Role.OWNER));
        }

        BuildConfig config(UUID repositoryId, String name) {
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
                    OWNER_ID,
                    AT,
                    OWNER_ID);
        }
    }

    private static final String OWNER_ID = "00000000-0000-0000-0000-0000000000c1";

    /** Runs the concurrent write exactly once, at the moment the caller opens the transaction. */
    private static final class Interleaving implements UnitOfWork {

        private final UnitOfWork delegate;
        private final Runnable concurrent;
        private final AtomicBoolean fired = new AtomicBoolean();

        Interleaving(UnitOfWork delegate, Runnable concurrent) {
            this.delegate = delegate;
            this.concurrent = concurrent;
        }

        @Override
        public <T> T run(Supplier<T> work) {
            if (fired.compareAndSet(false, true)) {
                concurrent.run();
            }
            return delegate.run(work);
        }
    }

    private static HikariDataSource pool(Path database, int connections) {
        HikariConfig config = new HikariConfig();
        // A bounded wait: the in-flight case needs the delete to wait for the writer's lock, and a wait that
        // outlived the test would look like a hang instead of a refusal.
        config.setJdbcUrl("jdbc:sqlite:" + database + "?busy_timeout=2000");
        config.setMaximumPoolSize(connections);
        return new HikariDataSource(config);
    }

    private static JdbcTemplate migrate(HikariDataSource dataSource) {
        new FlywayMigrator(dataSource);
        return new JdbcTemplate(dataSource);
    }

    private static int count(JdbcTemplate jdbc, String sql, Object... args) {
        Integer value = jdbc.queryForObject(sql, Integer.class, args);
        return value == null ? 0 : value;
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
