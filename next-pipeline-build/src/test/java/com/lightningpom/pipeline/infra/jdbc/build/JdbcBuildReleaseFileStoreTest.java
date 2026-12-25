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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.build.BuildReleaseBatch;
import com.lightningpom.core.build.BuildReleaseBatchStatus;
import com.lightningpom.core.build.BuildReleaseFileRollbackState;
import com.lightningpom.core.build.BuildReleaseRollback;
import com.lightningpom.core.build.BuildReleaseRollbackStatus;
import com.lightningpom.core.build.BuildReleaseStatus;
import com.lightningpom.core.build.BuildRun;
import com.lightningpom.core.build.BuildRunStatus;
import com.lightningpom.core.build.GitRepository;
import com.lightningpom.pipeline.core.build.BuildConfig;
import com.lightningpom.pipeline.core.build.BuildRelease;
import com.lightningpom.pipeline.core.build.BuildReleaseFile;
import com.lightningpom.pipeline.core.build.BuildReleaseFileAction;
import com.lightningpom.platform.infra.jdbc.SqliteFixture;
import com.lightningpom.platform.infra.jdbc.build.JdbcBuildRunStore;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The captured files of a release: what it changed on one machine, and where the old content is kept.
 *
 * <p>The uniqueness is a schema fact (V88's {@code uq_build_release_file_path}), not a read-then-write the
 * adapter hopes is still true; {@link #theSamePathCannotBeCapturedTwice} drives it through both the
 * adapter and a raw insert, because the adapter answers in its own words and the index is what makes that
 * answer trustworthy.
 */
class JdbcBuildReleaseFileStoreTest {

    private static final Instant AT = Instant.parse("2026-11-17T09:00:00Z");
    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final AgentId TARGET = new AgentId(UUID.randomUUID());
    private static final AgentId OTHER_TARGET = new AgentId(UUID.randomUUID());

    @Test
    void aCapturedFileReadsBackWithItsOldContent(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("files.db"))) {
            JdbcBuildReleaseFileStore files = store(fixture);
            Release release = release(fixture);

            files.capture(created(release, "apps/new.jar"));
            files.capture(replaced(release, "apps/old.jar", AT.plusMillis(1)));

            List<BuildReleaseFile> read = files.forBatch(TENANT, release.batchId());
            assertEquals(2, read.size());

            BuildReleaseFile created = read.getFirst();
            assertEquals("apps/new.jar", created.relativePath());
            assertEquals(BuildReleaseFileAction.CREATED, created.action());
            assertNull(created.oldSha256(), "a created file had no old content to keep");
            assertEquals(0L, created.oldSizeBytes());
            assertNull(created.backupPath());
            assertEquals(BuildReleaseFileRollbackState.PENDING, created.rollbackState());
            assertEquals(AT, created.capturedAt());
            assertNull(created.rolledBackAt());
            assertFalse(created.restorable(), "there is nothing to put back when the file did not exist");

            BuildReleaseFile replaced = read.get(1);
            assertEquals("apps/old.jar", replaced.relativePath());
            assertEquals(BuildReleaseFileAction.REPLACED, replaced.action());
            assertEquals("a".repeat(64), replaced.oldSha256());
            assertEquals(4096L, replaced.oldSizeBytes());
            assertEquals("spool/release-1/apps/old.jar", replaced.backupPath());
            assertTrue(replaced.restorable());
        }
    }

    /**
     * The unique-index witness: one release touches each path on a target once. The adapter turns the
     * violation into its own words; the raw insert proves the index itself is what refused it.
     */
    @Test
    void theSamePathCannotBeCapturedTwice(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("files.db"))) {
            JdbcBuildReleaseFileStore files = store(fixture);
            Release release = release(fixture);
            files.capture(created(release, "apps/one.jar"));

            IllegalStateException refused = assertThrows(
                    IllegalStateException.class,
                    () -> files.capture(created(release, "apps/one.jar")),
                    "a second row for the same path is a second fact about the same file, not a correction");
            assertTrue(
                    refused.getMessage().contains("already captured")
                            && refused.getMessage().contains("apps/one.jar"),
                    "the refusal says the path was already captured and names it: " + refused.getMessage());
            assertThrows(
                    DataAccessException.class,
                    () -> fixture.jdbc()
                            .update(
                                    "INSERT INTO build_release_file (tenant_id, id, batch_id, target_id,"
                                            + " relative_path, action, old_size_bytes, rollback_state,"
                                            + " captured_at_epoch_millis)"
                                            + " VALUES (?, ?, ?, ?, 'apps/one.jar', 'CREATED', 0, 'PENDING', ?)",
                                    TENANT.toString(),
                                    UUID.randomUUID().toString(),
                                    release.batchId().toString(),
                                    release.targetId().toString(),
                                    AT.toEpochMilli()),
                    "the index is the rule, not the adapter's read");
            assertEquals(1, files.forBatch(TENANT, release.batchId()).size());
        }
    }

    @Test
    void markingARollbackMovesTheRowOutOfPendingOnlyOnce(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("files.db"))) {
            JdbcBuildReleaseFileStore files = store(fixture);
            Release release = release(fixture);
            files.capture(replaced(release, "apps/one.jar"));

            assertTrue(files.markRollback(
                    TENANT,
                    release.batchId(),
                    release.targetId(),
                    "apps/one.jar",
                    BuildReleaseFileRollbackState.ROLLED_BACK,
                    AT.plusSeconds(5)));
            assertFalse(
                    files.markRollback(
                            TENANT,
                            release.batchId(),
                            release.targetId(),
                            "apps/one.jar",
                            BuildReleaseFileRollbackState.ROLLBACK_FAILED,
                            AT.plusSeconds(6)),
                    "the first ending wins: a row that already left the pending state is not moved again");

            BuildReleaseFile read = files.forBatch(TENANT, release.batchId()).getFirst();
            assertEquals(BuildReleaseFileRollbackState.ROLLED_BACK, read.rollbackState());
            assertEquals(AT.plusSeconds(5), read.rolledBackAt());
        }
    }

    @Test
    void clearingTakesTheWholeReleaseBack(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("files.db"))) {
            JdbcBuildReleaseFileStore files = store(fixture);
            Release release = release(fixture);
            files.capture(created(release, "apps/one.jar"));
            files.capture(replaced(release, "apps/two.jar"));

            assertEquals(2, files.clear(TENANT, release.batchId(), AT.plusSeconds(9)));
            assertTrue(files.forBatch(TENANT, release.batchId()).isEmpty());
            assertEquals(0, files.clear(TENANT, release.batchId(), AT.plusSeconds(10)), "nothing left to take back");
        }
    }

    /**
     * A release that was rolled back carries a target row with {@code ON DELETE RESTRICT} against its
     * rollback. The retention sweep has to take the targets first or the whole clear fails - the failure
     * that used to keep the batch alive for ever and made every later publish of the tenant report INTERNAL.
     */
    @Test
    void clearingAlsoTakesBackARolledBackReleaseAndItsTargets(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("files.db"))) {
            JdbcBuildReleaseFileStore files = store(fixture);
            Release release = release(fixture);
            files.capture(created(release, "apps/one.jar"));

            JdbcBuildReleaseRollbackStore rollbacks = new JdbcBuildReleaseRollbackStore(
                    fixture.jdbc(), new TransactionTemplate(new DataSourceTransactionManager(fixture.dataSource())));
            assertTrue(rollbacks.createRunning(
                    new BuildReleaseRollback(
                            UUID.randomUUID(),
                            TENANT,
                            release.batchId(),
                            BuildReleaseRollbackStatus.RUNNING,
                            1,
                            0,
                            0,
                            "operator-1",
                            AT,
                            null,
                            null,
                            null),
                    List.of(release.targetId())));

            assertEquals(1, files.clear(TENANT, release.batchId(), AT.plusSeconds(9)));
            assertEquals(
                    0,
                    fixture.jdbc()
                            .queryForObject(
                                    "SELECT COUNT(*) FROM build_release_rollback_target WHERE tenant_id = ?",
                                    Integer.class,
                                    TENANT.toString()),
                    "the target rows go with the rollback they named");
            assertEquals(
                    0,
                    fixture.jdbc()
                            .queryForObject(
                                    "SELECT COUNT(*) FROM build_release_rollback WHERE tenant_id = ?",
                                    Integer.class,
                                    TENANT.toString()));
        }
    }

    @Test
    void anotherTenantSeesNothing(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("files.db"))) {
            JdbcBuildReleaseFileStore files = store(fixture);
            Release release = release(fixture);
            files.capture(created(release, "apps/one.jar"));

            TenantId other = new TenantId(UUID.randomUUID());
            assertTrue(files.forBatch(other, release.batchId()).isEmpty());
            assertTrue(files.forTarget(other, release.batchId(), release.targetId())
                    .isEmpty());
            assertFalse(
                    files.markRollback(
                            other,
                            release.batchId(),
                            release.targetId(),
                            "apps/one.jar",
                            BuildReleaseFileRollbackState.ROLLED_BACK,
                            AT),
                    "another tenant's rollback changes nothing");
            assertEquals(
                    BuildReleaseFileRollbackState.PENDING,
                    files.forBatch(TENANT, release.batchId()).getFirst().rollbackState());
        }
    }

    @Test
    void aTargetReadsItsOwnFilesOfOneRelease(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("files.db"))) {
            JdbcBuildReleaseFileStore files = store(fixture);
            Release release = release(fixture);
            files.capture(created(release, "apps/one.jar"));
            files.capture(created(release, "apps/two.jar", release.otherTargetId()));

            assertEquals(
                    1,
                    files.forTarget(TENANT, release.batchId(), release.targetId())
                            .size());
            assertEquals(
                    "apps/one.jar",
                    files.forTarget(TENANT, release.batchId(), release.targetId())
                            .getFirst()
                            .relativePath());
            assertEquals(
                    1,
                    files.forTarget(TENANT, release.batchId(), release.otherTargetId())
                            .size(),
                    "the second machine's file belongs to the second machine");
        }
    }

    /**
     * The retention sweep's read: every captured file of one tenant, oldest first, and nothing of another
     * tenant's.
     */
    @Test
    void aTenantReadsEveryCapturedFileItOwnsAndNobodyElses(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("files.db"))) {
            JdbcBuildReleaseFileStore files = store(fixture);
            Release mine = release(fixture, TENANT);
            TenantId other = new TenantId(UUID.randomUUID());
            Release theirs = release(fixture, other);

            files.capture(created(mine, "apps/one.jar"));
            files.capture(replaced(mine, "apps/two.jar", AT.plusMillis(1)));
            files.capture(created(theirs, "apps/theirs.jar"));

            List<BuildReleaseFile> read = files.forTenant(TENANT);
            assertEquals(2, read.size());
            assertEquals(
                    List.of("apps/one.jar", "apps/two.jar"),
                    read.stream().map(BuildReleaseFile::relativePath).toList());
            assertEquals(
                    List.of("apps/theirs.jar"),
                    files.forTenant(other).stream()
                            .map(BuildReleaseFile::relativePath)
                            .toList());
        }
    }

    private static JdbcBuildReleaseFileStore store(SqliteFixture fixture) {
        return new JdbcBuildReleaseFileStore(
                fixture.jdbc(), new TransactionTemplate(new DataSourceTransactionManager(fixture.dataSource())));
    }

    private static BuildReleaseFile created(Release release, String path) {
        return created(release, path, release.targetId());
    }

    private static BuildReleaseFile created(Release release, String path, UUID target) {
        return new BuildReleaseFile(
                UUID.randomUUID(),
                release.tenant(),
                release.batchId(),
                target,
                path,
                BuildReleaseFileAction.CREATED,
                null,
                0L,
                null,
                BuildReleaseFileRollbackState.PENDING,
                AT,
                null);
    }

    private static BuildReleaseFile replaced(Release release, String path) {
        return replaced(release, path, AT);
    }

    private static BuildReleaseFile replaced(Release release, String path, Instant capturedAt) {
        return new BuildReleaseFile(
                UUID.randomUUID(),
                release.tenant(),
                release.batchId(),
                release.targetId(),
                path,
                BuildReleaseFileAction.REPLACED,
                "a".repeat(64),
                4096L,
                "spool/release-1/" + path,
                BuildReleaseFileRollbackState.PENDING,
                capturedAt,
                null);
    }

    /** One release with two targets: the batch and the target rows the captured files hang under. */
    private record Release(UUID batchId, UUID targetId, UUID otherTargetId, TenantId tenant) {}

    private static Release release(SqliteFixture fixture) {
        return release(fixture, TENANT);
    }

    private static Release release(SqliteFixture fixture, TenantId tenant) {
        BuildRun run = seedRun(fixture, tenant);
        UUID batchId = UUID.randomUUID();
        JdbcBuildReleaseStore releases = new JdbcBuildReleaseStore(
                fixture.jdbc(), new TransactionTemplate(new DataSourceTransactionManager(fixture.dataSource())));
        BuildRelease target = target(batchId, run, TARGET, 0);
        BuildRelease other = target(batchId, run, OTHER_TARGET, 1);
        BuildReleaseBatch batch = new BuildReleaseBatch(
                batchId,
                tenant,
                run.configId(),
                run.id(),
                BuildReleaseBatchStatus.RUNNING,
                2,
                0,
                0,
                null,
                null,
                "operator-1",
                AT,
                null,
                0,
                0,
                null,
                null);
        assertTrue(releases.createRunning(batch, List.of(target, other)));
        return new Release(batchId, target.id(), other.id(), tenant);
    }

    private static BuildRelease target(UUID batchId, BuildRun run, AgentId agent, int index) {
        return new BuildRelease(
                UUID.randomUUID(),
                batchId,
                run.tenant(),
                run.configId(),
                run.id(),
                BuildReleaseStatus.RUNNING,
                agent,
                "artifacts",
                "apps",
                false,
                null,
                null,
                "operator-1",
                AT,
                null,
                null,
                0,
                0,
                null,
                null);
    }

    /** Seeds one repository, configuration and succeeded run; answers the run. */
    private static BuildRun seedRun(SqliteFixture fixture, TenantId tenant) {
        JdbcGitRepositoryStore repositories = new JdbcGitRepositoryStore(fixture.jdbc());
        GitRepository repository = new GitRepository(
                UUID.randomUUID(),
                tenant,
                "https://git.example.com/acme/widget-" + UUID.randomUUID() + ".git",
                "ops",
                new SealedSecret("sealed-1", 1),
                "owner-1",
                AT);
        repositories.create(repository);
        BuildConfig config = new BuildConfig(
                UUID.randomUUID(),
                tenant,
                "widget-" + UUID.randomUUID(),
                repository.id(),
                "main",
                "mvn -B package",
                List.of("target/app.jar"),
                14,
                AT,
                "owner-1",
                AT,
                "owner-1");
        new JdbcBuildConfigStore(fixture.jdbc()).create(config);
        JdbcBuildRunStore runs = new JdbcBuildRunStore(fixture.jdbc());
        BuildRun queued = runs.createQueued(
                tenant, UUID.randomUUID(), config.id(), new AgentId(UUID.randomUUID()), "owner-1", AT);
        runs.markRunning(tenant, queued.id(), AT);
        runs.finish(
                tenant,
                queued.id(),
                BuildRunStatus.SUCCEEDED,
                0,
                null,
                "0123456789abcdef0123456789abcdef01234567",
                false,
                AT.plusSeconds(1));
        return runs.find(tenant, queued.id()).orElseThrow();
    }
}
