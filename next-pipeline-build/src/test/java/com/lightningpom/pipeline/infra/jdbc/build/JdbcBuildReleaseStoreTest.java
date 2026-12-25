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
import com.lightningpom.core.build.BuildReleaseStatus;
import com.lightningpom.core.build.BuildRun;
import com.lightningpom.core.build.BuildRunStatus;
import com.lightningpom.core.build.GitRepository;
import com.lightningpom.pipeline.core.build.BuildConfig;
import com.lightningpom.pipeline.core.build.BuildRelease;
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
 * The release rows: one running batch per run, the per-target terminals, the batch aggregate, and the run
 * reference the engine holds.
 *
 * <p>The uniqueness is a schema fact (V58's {@code running_run_id} over {@code uq_build_release_running}), not a
 * read-then-write the adapter hopes is still true; {@link #aSecondRunningReleaseIsRefused} drives it through both
 * the adapter and a raw insert, because the adapter answers false and the index is what makes that answer
 * trustworthy.
 */
class JdbcBuildReleaseStoreTest {

    private static final Instant AT = Instant.parse("2026-11-15T09:00:00Z");
    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final AgentId RUNNER = new AgentId(UUID.randomUUID());
    private static final AgentId TARGET = new AgentId(UUID.randomUUID());
    private static final AgentId TARGET_TWO = new AgentId(UUID.randomUUID());

    @Test
    void aCancelFlipsOnceAndACancelledTerminalRoundTrips(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("cancel.db"))) {
            JdbcBuildReleaseStore releases = store(fixture);
            BuildRun run = seedRun(fixture);
            UUID batchId = UUID.randomUUID();
            BuildReleaseBatch batch = batch(batchId, run, null, null, 1);
            assertTrue(releases.createRunning(batch, List.of(target(batchId, run, TARGET, "artifacts", "apps", 0))));

            assertFalse(releases.cancelRequested(TENANT, batchId));
            assertTrue(releases.requestCancel(TENANT, batchId, AT));
            assertFalse(releases.requestCancel(TENANT, batchId, AT.plusSeconds(1)), "the first cancel wins");
            assertTrue(releases.cancelRequested(TENANT, batchId));

            UUID targetId = releases.targets(TENANT, batchId).getFirst().id();
            assertTrue(releases.finishTarget(
                    TENANT, targetId, BuildReleaseStatus.CANCELLED, 0, 0L, null, null, AT.plusSeconds(2)));
            assertTrue(releases.finishBatch(
                    TENANT, batchId, BuildReleaseBatchStatus.CANCELLED, 0, 0, 0, 0L, null, null, AT.plusSeconds(3)));

            BuildReleaseBatch finished = releases.findBatch(TENANT, batchId).orElseThrow();
            assertEquals(BuildReleaseBatchStatus.CANCELLED, finished.status());
            assertEquals(
                    BuildReleaseStatus.CANCELLED,
                    releases.targets(TENANT, batchId).getFirst().status());
            assertFalse(releases.cancelRequested(TENANT, batchId) == false, "the intent survives the terminal");
        }
    }

    @Test
    void createRunningWritesTheBatchAndItsTargets(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("releases.db"))) {
            JdbcBuildReleaseStore releases = store(fixture);
            BuildRun run = seedRun(fixture);
            UUID batchId = UUID.randomUUID();
            UUID preScript = UUID.randomUUID();
            BuildReleaseBatch batch = batch(batchId, run, preScript, null, 1);
            BuildRelease target = target(batchId, run, TARGET, "artifacts", "apps/widget", 0);

            assertTrue(releases.createRunning(batch, List.of(target)));

            BuildReleaseBatch found = releases.findBatch(TENANT, batchId).orElseThrow();
            assertEquals(BuildReleaseBatchStatus.RUNNING, found.status());
            assertEquals(run.configId(), found.configId());
            assertEquals(run.id(), found.runId());
            assertEquals(1, found.targetCount());
            assertEquals(0, found.succeededCount());
            assertEquals(0, found.failedCount());
            assertEquals(preScript, found.preScriptId());
            assertNull(found.postScriptId());
            assertEquals("operator-1", found.requestedBy());
            assertEquals(AT, found.requestedAt());
            assertNull(found.finishedAt());

            BuildRelease foundTarget = releases.targets(TENANT, batchId).getFirst();
            assertEquals(BuildReleaseStatus.RUNNING, foundTarget.status());
            assertEquals(batchId, foundTarget.batchId());
            assertEquals(TARGET, foundTarget.targetAgentId());
            assertEquals("artifacts", foundTarget.rootId());
            assertEquals("apps/widget", foundTarget.targetPath());
            assertNull(foundTarget.startedAt());
            assertNull(foundTarget.finishedAt());
            assertEquals(
                    batchId,
                    releases.findRunningForRun(TENANT, run.id()).orElseThrow().id(),
                    "the running claim is addressed by the run, which is the only thing the start route has");
        }
    }

    /**
     * The unique-index witness: one run may have at most one batch running. The adapter turns the violation
     * into false; the raw insert proves the index itself is what refused it.
     */
    @Test
    void aSecondRunningReleaseIsRefused(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("releases.db"))) {
            JdbcBuildReleaseStore releases = store(fixture);
            BuildRun run = seedRun(fixture);
            assertTrue(create(releases, run, UUID.randomUUID()));

            assertFalse(
                    create(releases, run, UUID.randomUUID()),
                    "two drivers on one artifact tree would interleave their pushes and their counts");
            assertThrows(
                    DataAccessException.class,
                    () -> fixture.jdbc()
                            .update(
                                    "INSERT INTO build_release_batch (tenant_id, id, config_id, run_id,"
                                            + " running_run_id, status, target_count, succeeded_count, failed_count,"
                                            + " requested_by, requested_at_epoch_millis, artifact_count,"
                                            + " artifact_bytes)"
                                            + " VALUES (?, ?, ?, ?, ?, 'RUNNING', 1, 0, 0, 'operator-1', ?, 0, 0)",
                                    TENANT.toString(),
                                    UUID.randomUUID().toString(),
                                    run.configId().toString(),
                                    run.id().toString(),
                                    run.id().toString(),
                                    AT.toEpochMilli()),
                    "the index is the rule, not the adapter's read");
        }
    }

    @Test
    void theFirstTerminalWinsAndFreesTheRunForAnotherRelease(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("releases.db"))) {
            JdbcBuildReleaseStore releases = store(fixture);
            BuildRun run = seedRun(fixture);
            UUID batchId = UUID.randomUUID();
            BuildRelease target = target(batchId, run, TARGET, "artifacts", "apps/widget", 0);
            assertTrue(releases.createRunning(batch(batchId, run, null, null, 1), List.of(target)));

            assertTrue(releases.finishTarget(
                    TENANT, target.id(), BuildReleaseStatus.SUCCEEDED, 2, 4_096L, null, null, AT.plusSeconds(5)));
            assertFalse(
                    releases.finishTarget(
                            TENANT,
                            target.id(),
                            BuildReleaseStatus.FAILED,
                            0,
                            0L,
                            "PUSH_FAILED",
                            "late",
                            AT.plusSeconds(6)),
                    "a terminal row is evidence, not a cursor");
            assertTrue(releases.finishBatch(
                    TENANT,
                    batchId,
                    BuildReleaseBatchStatus.SUCCEEDED,
                    1,
                    0,
                    2,
                    4_096L,
                    null,
                    null,
                    AT.plusSeconds(5)));
            assertFalse(
                    releases.finishBatch(
                            TENANT,
                            batchId,
                            BuildReleaseBatchStatus.FAILED,
                            0,
                            1,
                            2,
                            4_096L,
                            "TARGETS_FAILED",
                            "late",
                            AT.plusSeconds(6)),
                    "a terminal batch is evidence, not a cursor");

            BuildReleaseBatch finished = releases.findBatch(TENANT, batchId).orElseThrow();
            assertEquals(BuildReleaseBatchStatus.SUCCEEDED, finished.status());
            assertEquals(1, finished.succeededCount());
            assertEquals(0, finished.failedCount());
            assertEquals(2, finished.artifactCount());
            assertEquals(4_096L, finished.artifactBytes());
            assertEquals(AT.plusSeconds(5), finished.finishedAt());
            assertTrue(releases.findRunningForRun(TENANT, run.id()).isEmpty());
            assertTrue(
                    create(releases, run, UUID.randomUUID()),
                    "the slot is the running claim, not the run's whole history; a retry is a new batch");
        }
    }

    @Test
    void aPartialBatchKeepsTheCountsOfBothSides(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("releases.db"))) {
            JdbcBuildReleaseStore releases = store(fixture);
            BuildRun run = seedRun(fixture);
            UUID batchId = UUID.randomUUID();
            BuildRelease one = target(batchId, run, TARGET, "artifacts", "apps/one", 0);
            BuildRelease two = target(batchId, run, TARGET_TWO, "artifacts", "apps/two", 1);
            assertTrue(releases.createRunning(batch(batchId, run, null, null, 2), List.of(one, two)));

            assertTrue(releases.finishTarget(
                    TENANT, one.id(), BuildReleaseStatus.SUCCEEDED, 2, 100L, null, null, AT.plusSeconds(3)));
            assertTrue(releases.finishTarget(
                    TENANT, two.id(), BuildReleaseStatus.FAILED, 1, 40L, "PUSH_FAILED", "no dir", AT.plusSeconds(4)));
            assertTrue(releases.finishBatch(
                    TENANT, batchId, BuildReleaseBatchStatus.PARTIAL, 1, 1, 3, 140L, null, null, AT.plusSeconds(4)));

            BuildReleaseBatch finished = releases.findBatch(TENANT, batchId).orElseThrow();
            assertEquals(BuildReleaseBatchStatus.PARTIAL, finished.status());
            assertEquals(1, finished.succeededCount());
            assertEquals(1, finished.failedCount());
            assertEquals(3, finished.artifactCount());
            assertEquals(140L, finished.artifactBytes());
            assertNull(finished.failureReason(), "a partial batch has no single reason; its targets do");
            assertEquals(
                    1,
                    releases.targets(TENANT, batchId).stream()
                            .filter(target -> target.status() == BuildReleaseStatus.SUCCEEDED)
                            .count());
        }
    }

    @Test
    void aReleaseOfAnotherTenantIsNotVisible(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("releases.db"))) {
            JdbcBuildReleaseStore releases = store(fixture);
            BuildRun run = seedRun(fixture);
            UUID batchId = UUID.randomUUID();
            BuildRelease target = target(batchId, run, TARGET, "artifacts", "apps/widget", 0);
            assertTrue(releases.createRunning(batch(batchId, run, null, null, 1), List.of(target)));

            TenantId other = new TenantId(UUID.randomUUID());
            assertTrue(releases.findBatch(other, batchId).isEmpty());
            assertTrue(releases.targets(other, batchId).isEmpty());
            assertFalse(
                    releases.finishTarget(other, target.id(), BuildReleaseStatus.SUCCEEDED, 0, 0L, null, null, AT),
                    "another tenant's finish changes nothing");
        }
    }

    @Test
    void anUnknownRunIsRefusedByTheEngine(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("releases.db"))) {
            JdbcBuildReleaseStore releases = store(fixture);
            BuildRun run = seedRun(fixture);
            UUID batchId = UUID.randomUUID();
            BuildReleaseBatch batch = new BuildReleaseBatch(
                    batchId,
                    TENANT,
                    run.configId(),
                    UUID.randomUUID(),
                    BuildReleaseBatchStatus.RUNNING,
                    1,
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
            BuildRelease target = new BuildRelease(
                    UUID.randomUUID(),
                    batchId,
                    TENANT,
                    run.configId(),
                    batch.runId(),
                    BuildReleaseStatus.RUNNING,
                    TARGET,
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

            assertThrows(
                    DataAccessException.class,
                    () -> releases.createRunning(batch, List.of(target)),
                    "a release without its run is history nobody can read; the trigger holds the key");
        }
    }

    /**
     * Two rows for the same place in one batch would make "how many succeeded" count the same machine twice.
     * The use case refuses it first; this drives the unique index, and the transaction rollback is part of the
     * claim: a refused batch leaves no half-written parent either.
     */
    @Test
    void theSamePlaceCannotBeNamedTwiceInOneBatch(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("releases.db"))) {
            JdbcBuildReleaseStore releases = store(fixture);
            BuildRun run = seedRun(fixture);
            UUID batchId = UUID.randomUUID();
            BuildRelease one = target(batchId, run, TARGET, "artifacts", "apps/widget", 0);
            BuildRelease two = target(batchId, run, TARGET, "artifacts", "apps/widget", 1);

            assertThrows(
                    DataAccessException.class,
                    () -> releases.createRunning(batch(batchId, run, null, null, 2), List.of(one, two)));
            assertTrue(releases.findBatch(TENANT, batchId).isEmpty(), "the batch insert rolled back with the child");
        }
    }

    @Test
    void recentListsAreNewestFirstAndScoped(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("releases.db"))) {
            JdbcBuildReleaseStore releases = store(fixture);
            BuildRun run = seedRun(fixture);
            UUID first = UUID.randomUUID();
            UUID second = UUID.randomUUID();
            BuildRelease firstTarget = target(first, run, TARGET, "artifacts", "apps/one", 0);
            BuildRelease secondTarget = target(second, run, TARGET_TWO, "artifacts", "apps/two", 0);
            assertTrue(releases.createRunning(
                    new BuildReleaseBatch(
                            first,
                            TENANT,
                            run.configId(),
                            run.id(),
                            BuildReleaseBatchStatus.RUNNING,
                            1,
                            0,
                            0,
                            null,
                            null,
                            "operator-1",
                            AT.minusSeconds(10),
                            null,
                            0,
                            0,
                            null,
                            null),
                    List.of(firstTarget)));
            releases.finishTarget(
                    TENANT, firstTarget.id(), BuildReleaseStatus.SUCCEEDED, 0, 0L, null, null, AT.minusSeconds(9));
            releases.finishBatch(
                    TENANT, first, BuildReleaseBatchStatus.SUCCEEDED, 1, 0, 0, 0L, null, null, AT.minusSeconds(9));
            assertTrue(releases.createRunning(
                    new BuildReleaseBatch(
                            second,
                            TENANT,
                            run.configId(),
                            run.id(),
                            BuildReleaseBatchStatus.RUNNING,
                            1,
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
                            null),
                    List.of(secondTarget)));

            List<BuildReleaseBatch> recent = releases.recentForRun(TENANT, run.id(), 10);
            assertEquals(
                    List.of(second, first),
                    recent.stream().map(BuildReleaseBatch::id).toList());
            assertEquals(2, releases.recentForConfig(TENANT, run.configId(), 10).size());
            assertEquals(1, releases.recentForConfig(TENANT, run.configId(), 1).size());
        }
    }

    private static JdbcBuildReleaseStore store(SqliteFixture fixture) {
        return new JdbcBuildReleaseStore(
                fixture.jdbc(), new TransactionTemplate(new DataSourceTransactionManager(fixture.dataSource())));
    }

    private static BuildReleaseBatch batch(UUID batchId, BuildRun run, UUID pre, UUID post, int targetCount) {
        return new BuildReleaseBatch(
                batchId,
                TENANT,
                run.configId(),
                run.id(),
                BuildReleaseBatchStatus.RUNNING,
                targetCount,
                0,
                0,
                pre,
                post,
                "operator-1",
                AT,
                null,
                0,
                0,
                null,
                null);
    }

    private static BuildRelease target(UUID batchId, BuildRun run, AgentId agent, String root, String path, int index) {
        return new BuildRelease(
                UUID.randomUUID(),
                batchId,
                TENANT,
                run.configId(),
                run.id(),
                BuildReleaseStatus.RUNNING,
                agent,
                root,
                path,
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

    private static boolean create(JdbcBuildReleaseStore releases, BuildRun run, UUID batchId) {
        BuildRelease target = target(batchId, run, TARGET, "artifacts", "apps/widget", 0);
        return releases.createRunning(batch(batchId, run, null, null, 1), List.of(target));
    }

    /** Seeds one repository, configuration and succeeded run; answers the run. */
    private static BuildRun seedRun(SqliteFixture fixture) {
        JdbcGitRepositoryStore repositories = new JdbcGitRepositoryStore(fixture.jdbc());
        GitRepository repository = new GitRepository(
                UUID.randomUUID(),
                TENANT,
                "https://git.example.com/acme/widget-" + UUID.randomUUID() + ".git",
                "ops",
                new SealedSecret("sealed-1", 1),
                "owner-1",
                AT);
        repositories.create(repository);
        BuildConfig config = new BuildConfig(
                UUID.randomUUID(),
                TENANT,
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
        BuildRun queued = runs.createQueued(TENANT, UUID.randomUUID(), config.id(), RUNNER, "owner-1", AT);
        runs.markRunning(TENANT, queued.id(), AT);
        runs.finish(
                TENANT,
                queued.id(),
                BuildRunStatus.SUCCEEDED,
                0,
                null,
                "0123456789abcdef0123456789abcdef01234567",
                false,
                AT.plusSeconds(1));
        return runs.find(TENANT, queued.id()).orElseThrow();
    }
}
