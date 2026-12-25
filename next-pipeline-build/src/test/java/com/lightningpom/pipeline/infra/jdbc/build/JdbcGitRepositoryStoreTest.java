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
import com.lightningpom.core.build.BuildRepositoryInUseException;
import com.lightningpom.core.build.GitRepository;
import com.lightningpom.core.build.GitRepositoryNotFoundException;
import com.lightningpom.core.build.GitRepositoryTakenException;
import com.lightningpom.core.build.RepositoryKind;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.security.ResolvedScope;
import com.lightningpom.pipeline.core.build.BuildConfig;
import com.lightningpom.platform.infra.jdbc.SqliteFixture;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class JdbcGitRepositoryStoreTest {

    private static final Instant AT = Instant.parse("2026-11-14T09:00:00Z");
    private static final TenantId TENANT = TenantId.STANDALONE;

    @Test
    void aRepositoryRoundTripsWithinItsTenant(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("repositories.db"))) {
            JdbcGitRepositoryStore store = new JdbcGitRepositoryStore(fixture.jdbc());
            GitRepository repository = repository(TENANT, "https://git.example.com/acme/widget.git", "sealed-1");
            store.create(repository);

            GitRepository read = store.find(TENANT, repository.id()).orElseThrow();
            assertEquals("https://git.example.com/acme/widget.git", read.url());
            assertEquals("ops", read.username());
            assertEquals("sealed-1", read.secret().ciphertext());
            assertEquals(1, read.secret().keyVersion());
            assertEquals(AT, read.createdAt());
            assertEquals(
                    repository.id(),
                    store.findByUrl(TENANT, "https://git.example.com/acme/widget.git")
                            .orElseThrow()
                            .id());
            assertEquals(1, store.list(TENANT).size());
            assertTrue(store.list(new TenantId(UUID.randomUUID())).isEmpty());
            assertTrue(store.findByUrl(new TenantId(UUID.randomUUID()), "https://git.example.com/acme/widget.git")
                    .isEmpty());
        }
    }

    @Test
    void anSvnRepositoryRoundTripsWithItsOwnFields(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("repositories.db"))) {
            JdbcGitRepositoryStore store = new JdbcGitRepositoryStore(fixture.jdbc());
            GitRepository repository = svnRepository(TENANT, "svn://svn.example.com/acme/trunk", "svn-sealed-1");
            store.create(repository);

            GitRepository read = store.find(TENANT, repository.id()).orElseThrow();
            assertEquals(RepositoryKind.SVN, read.kind());
            assertEquals("svn://svn.example.com/acme/trunk", read.svnUrl());
            assertEquals("svn-ops", read.svnUsername());
            assertEquals("svn-sealed-1", read.svnSecret().ciphertext());
            assertEquals("trust-anchor", read.svnTrustAnchor());
            Assertions.assertNull(read.url());
            Assertions.assertNull(read.secret());
            assertTrue(
                    store.findByUrl(TENANT, "svn://svn.example.com/acme/trunk").isEmpty(),
                    "the git url lookup is not a second address namespace");
            assertEquals(1, store.list(TENANT).size());
        }
    }

    @Test
    void oneSvnUrlPerTenantOnly(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("repositories.db"))) {
            JdbcGitRepositoryStore store = new JdbcGitRepositoryStore(fixture.jdbc());
            store.create(svnRepository(TENANT, "svn://svn.example.com/acme/trunk", "svn-sealed-1"));

            assertThrows(
                    GitRepositoryTakenException.class,
                    () -> store.create(svnRepository(TENANT, "svn://svn.example.com/acme/trunk", "svn-sealed-2")));
            store.create(
                    svnRepository(new TenantId(UUID.randomUUID()), "svn://svn.example.com/acme/trunk", "svn-sealed-3"));
            assertEquals(1, store.list(TENANT).size());
        }
    }

    @Test
    void thePageIsScopedToTheCallersRows(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("repositories.db"))) {
            JdbcGitRepositoryStore store = new JdbcGitRepositoryStore(fixture.jdbc());
            store.create(repository(TENANT, "https://git.example.com/acme/one.git", "sealed-1"));
            store.create(repository(TENANT, "https://git.example.com/acme/two.git", "sealed-2"));

            var page = store.page(TENANT, ResolvedScope.all(), "owner-1", PageRequest.of(1, 20));
            assertEquals(2, page.records().size());
            assertEquals(2, page.total());

            assertTrue(
                    store.page(TENANT, ResolvedScope.empty(), "owner-1", PageRequest.of(1, 20))
                            .records()
                            .isEmpty(),
                    "no scope means no rows, even though the tenant has two");
        }
    }

    /**
     * The witness {@code ConstraintIndexInventoryTest} names for {@code uq_git_repository_url}: the second
     * insert has to meet the index, not a read-then-write in this adapter.
     */
    @Test
    void oneUrlPerTenantOnly(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("repositories.db"))) {
            JdbcGitRepositoryStore store = new JdbcGitRepositoryStore(fixture.jdbc());
            store.create(repository(TENANT, "https://git.example.com/acme/widget.git", "sealed-1"));

            assertThrows(
                    GitRepositoryTakenException.class,
                    () -> store.create(repository(TENANT, "https://git.example.com/acme/widget.git", "sealed-2")));
            // The same url in another tenant is another row, not a clash.
            store.create(repository(new TenantId(UUID.randomUUID()), "https://git.example.com/acme/widget.git", "s3"));
            assertEquals(1, store.list(TENANT).size());
        }
    }

    @Test
    void aForgottenRowStaysForgottenAndTheDeleteIsHonest(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("repositories.db"))) {
            JdbcGitRepositoryStore store = new JdbcGitRepositoryStore(fixture.jdbc());
            GitRepository repository = repository(TENANT, "https://git.example.com/acme.git", "sealed-1");
            store.create(repository);

            assertTrue(store.delete(TENANT, repository.id()));
            assertFalse(store.delete(TENANT, repository.id()));
            assertTrue(store.find(TENANT, repository.id()).isEmpty());
        }
    }

    /**
     * The engine half of the reference (V50): the delete of a repository a configuration still names is the
     * store's conflict, in the words the use case speaks. The use-case check in front of the delete answers
     * the calm path; this is the same refusal from the layer that cannot race.
     */
    @Test
    void theEngineRefusesADeleteAConfigurationStillNames(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("repositories.db"))) {
            JdbcGitRepositoryStore store = new JdbcGitRepositoryStore(fixture.jdbc());
            JdbcBuildConfigStore configs = new JdbcBuildConfigStore(fixture.jdbc());
            GitRepository repository = repository(TENANT, "https://git.example.com/acme.git", "sealed-1");
            store.create(repository);
            configs.create(config(repository.id(), "main"));

            assertThrows(
                    BuildRepositoryInUseException.class,
                    () -> store.delete(TENANT, repository.id()),
                    "the key refuses the removal the use-case check would have answered");
            assertTrue(store.find(TENANT, repository.id()).isPresent(), "the repository row stands");

            // Once the configuration is gone the same delete goes through: the key answers the reference,
            // not the row's existence.
            assertTrue(configs.delete(TENANT, firstConfigId(configs)));
            assertTrue(store.delete(TENANT, repository.id()));
        }
    }

    /**
     * The witness the review asked for: two threads, one deleting the repository, one creating the
     * configuration that names it. The application-level checks cannot hold under that race - each reads
     * state it does not own - but every outcome the engine allows leaves zero configurations naming a
     * repository that is not there, because the key answers whichever write arrived second.
     */
    @Test
    void aRepositoryAndItsReferringConfigCannotBothLand(@TempDir Path dir) throws Exception {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("repositories.db"))) {
            JdbcGitRepositoryStore store = new JdbcGitRepositoryStore(fixture.jdbc());
            JdbcBuildConfigStore configs = new JdbcBuildConfigStore(fixture.jdbc());
            ExecutorService pool = Executors.newFixedThreadPool(
                    2,
                    Thread.ofPlatform()
                            .name("jdbc-repository-reference-race-", 0)
                            .factory());
            try {
                for (int round = 0; round < 8; round++) {
                    GitRepository repository = repository(
                            TENANT, "https://git.example.com/acme/round-" + round + ".git", "sealed-" + round);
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

                    Integer dangling = fixture.jdbc()
                            .queryForObject(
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
    }

    private static GitRepository repository(TenantId tenant, String url, String ciphertext) {
        return new GitRepository(UUID.randomUUID(), tenant, url, "ops", new SealedSecret(ciphertext, 1), "owner-1", AT);
    }

    private static GitRepository svnRepository(TenantId tenant, String url, String ciphertext) {
        return GitRepository.svn(
                UUID.randomUUID(),
                tenant,
                url,
                "svn-ops",
                new SealedSecret(ciphertext, 1),
                "trust-anchor",
                "owner-1",
                AT);
    }

    private static UUID firstConfigId(JdbcBuildConfigStore configs) {
        return configs.list(TENANT).getFirst().id();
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
