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
import com.lightningpom.core.build.BuildReleaseRollback;
import com.lightningpom.core.build.BuildReleaseRollbackStatus;
import com.lightningpom.core.build.BuildReleaseStatus;
import com.lightningpom.core.build.BuildRun;
import com.lightningpom.core.build.BuildRunStatus;
import com.lightningpom.core.build.GitRepository;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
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
 * The rollback rows: one attempt over one release's files, its running claim, and its ending.
 *
 * <p>The claim is a schema fact (V88's {@code uq_build_release_rollback_running}), not a read-then-write
 * the adapter hopes is still true; {@link #aSecondRollbackOverTheSameReleaseIsRefused} drives it through
 * both the adapter and a raw insert, because the adapter answers false and the index is what makes that
 * answer trustworthy.
 */
class JdbcBuildReleaseRollbackStoreTest {

    private static final Instant AT = Instant.parse("2026-11-17T09:00:00Z");
    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final AgentId TARGET = new AgentId(UUID.randomUUID());
    private static final AgentId TARGET_TWO = new AgentId(UUID.randomUUID());

    @Test
    void aRunningRollbackIsWrittenAndFound(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("rollback.db"))) {
            JdbcBuildReleaseRollbackStore rollbacks = store(fixture);
            UUID batchId = release(fixture);

            UUID id = UUID.randomUUID();
            assertTrue(rollbacks.createRunning(
                    running(id, batchId, 2), List.of(targetId(batchId, 0), targetId(batchId, 1))));

            BuildReleaseRollback found = rollbacks.find(TENANT, id).orElseThrow();
            assertEquals(id, found.id());
            assertEquals(batchId, found.batchId());
            assertEquals(BuildReleaseRollbackStatus.RUNNING, found.status());
            assertEquals(2, found.targetCount());
            assertEquals(
                    List.of(targetId(batchId, 0), targetId(batchId, 1)).stream()
                            .sorted()
                            .toList(),
                    rollbacks.targetIds(TENANT, id).stream().sorted().toList());
            assertEquals(0, found.succeededCount());
            assertEquals(0, found.failedCount());
            assertEquals("operator-1", found.requestedBy());
            assertEquals(AT, found.requestedAt());
            assertNull(found.finishedAt(), "a running rollback has not finished anything yet");
        }
    }

    @Test
    void aSubsetOfTargetsIsPersistedAndScoped(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("rollback.db"))) {
            JdbcBuildReleaseRollbackStore rollbacks = store(fixture);
            UUID batchId = release(fixture);
            UUID id = UUID.randomUUID();

            assertTrue(rollbacks.createRunning(running(id, batchId, 1), List.of(targetId(batchId, 0))));

            assertEquals(List.of(targetId(batchId, 0)), rollbacks.targetIds(TENANT, id));
            TenantId other = new TenantId(UUID.randomUUID());
            assertTrue(rollbacks.targetIds(other, id).isEmpty());
        }
    }

    @Test
    void aRollbackNeedsOneDistinctPersistedIdPerTarget(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("rollback.db"))) {
            JdbcBuildReleaseRollbackStore rollbacks = store(fixture);
            UUID batchId = release(fixture);

            assertThrows(
                    IllegalArgumentException.class,
                    () -> rollbacks.createRunning(
                            running(UUID.randomUUID(), batchId, 2),
                            List.of(targetId(batchId, 0), targetId(batchId, 0))));
        }
    }

    /**
     * The unique-index witness: one release may have one rollback running over its files. The adapter turns
     * the violation into false; the raw insert proves the index itself is what refused it.
     */
    @Test
    void aSecondRollbackOverTheSameReleaseIsRefused(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("rollback.db"))) {
            JdbcBuildReleaseRollbackStore rollbacks = store(fixture);
            UUID batchId = release(fixture);
            assertTrue(rollbacks.createRunning(running(UUID.randomUUID(), batchId, 1), List.of(targetId(batchId, 0))));

            assertFalse(
                    rollbacks.createRunning(running(UUID.randomUUID(), batchId, 1), List.of(targetId(batchId, 0))),
                    "two rollbacks over one release's files would undo the same file twice");
            assertThrows(
                    DataAccessException.class,
                    () -> fixture.jdbc()
                            .update(
                                    "INSERT INTO build_release_rollback (tenant_id, id, batch_id, running_batch_id,"
                                            + " status, target_count, succeeded_count, failed_count, requested_by,"
                                            + " requested_at_epoch_millis)"
                                            + " VALUES (?, ?, ?, ?, 'RUNNING', 1, 0, 0, 'operator-1', ?)",
                                    TENANT.toString(),
                                    UUID.randomUUID().toString(),
                                    batchId.toString(),
                                    batchId.toString(),
                                    AT.toEpochMilli()),
                    "the index is the rule, not the adapter's read");
        }
    }

    @Test
    void theFirstEndingWinsAndFreesTheReleaseForAnotherAttempt(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("rollback.db"))) {
            JdbcBuildReleaseRollbackStore rollbacks = store(fixture);
            UUID batchId = release(fixture);
            UUID id = UUID.randomUUID();
            assertTrue(rollbacks.createRunning(running(id, batchId, 1), List.of(targetId(batchId, 0))));

            assertTrue(rollbacks.finish(
                    TENANT, id, BuildReleaseRollbackStatus.SUCCEEDED, 1, 0, null, null, AT.plusSeconds(5)));
            assertFalse(
                    rollbacks.finish(
                            TENANT,
                            id,
                            BuildReleaseRollbackStatus.FAILED,
                            0,
                            1,
                            "TARGETS_FAILED",
                            "late",
                            AT.plusSeconds(6)),
                    "a terminal rollback is evidence, not a cursor");

            BuildReleaseRollback finished = rollbacks.find(TENANT, id).orElseThrow();
            assertEquals(BuildReleaseRollbackStatus.SUCCEEDED, finished.status());
            assertEquals(1, finished.succeededCount());
            assertEquals(0, finished.failedCount());
            assertEquals(AT.plusSeconds(5), finished.finishedAt());
            assertNull(finished.failureReason());

            assertTrue(
                    rollbacks.createRunning(running(UUID.randomUUID(), batchId, 1), List.of(targetId(batchId, 0))),
                    "the slot is the running claim, not the release's whole history; a retry is a new row");
        }
    }

    @Test
    void aPartialRollbackKeepsTheCountsOfBothSides(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("rollback.db"))) {
            JdbcBuildReleaseRollbackStore rollbacks = store(fixture);
            UUID batchId = release(fixture);
            UUID id = UUID.randomUUID();
            assertTrue(rollbacks.createRunning(
                    running(id, batchId, 2), List.of(targetId(batchId, 0), targetId(batchId, 1))));

            assertTrue(rollbacks.finish(
                    TENANT, id, BuildReleaseRollbackStatus.PARTIAL, 1, 1, null, null, AT.plusSeconds(5)));

            BuildReleaseRollback finished = rollbacks.find(TENANT, id).orElseThrow();
            assertEquals(BuildReleaseRollbackStatus.PARTIAL, finished.status());
            assertEquals(1, finished.succeededCount());
            assertEquals(1, finished.failedCount());
            assertNull(finished.failureReason(), "a partial rollback has no single reason; its targets do");
        }
    }

    @Test
    void recentRollbacksAreNewestFirstAndScoped(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("rollback.db"))) {
            JdbcBuildReleaseRollbackStore rollbacks = store(fixture);
            UUID batchId = release(fixture);
            UUID other = release(fixture);

            UUID first = UUID.randomUUID();
            UUID second = UUID.randomUUID();
            assertTrue(rollbacks.createRunning(running(first, batchId, 1), List.of(targetId(batchId, 0))));
            assertTrue(rollbacks.finish(
                    TENANT, first, BuildReleaseRollbackStatus.SUCCEEDED, 1, 0, null, null, AT.plusSeconds(1)));
            assertTrue(rollbacks.createRunning(
                    running(second, batchId, 1, AT.plusSeconds(1)), List.of(targetId(batchId, 0))));

            List<BuildReleaseRollback> recent = rollbacks.recentForBatch(TENANT, batchId, 10);
            assertEquals(
                    List.of(second, first),
                    recent.stream().map(BuildReleaseRollback::id).toList());
            assertEquals(1, rollbacks.recentForBatch(TENANT, batchId, 1).size());
            assertTrue(rollbacks.recentForBatch(TENANT, other, 10).isEmpty(), "another release is another history");
        }
    }

    @Test
    void anotherTenantSeesNothing(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("rollback.db"))) {
            JdbcBuildReleaseRollbackStore rollbacks = store(fixture);
            UUID batchId = release(fixture);
            UUID id = UUID.randomUUID();
            assertTrue(rollbacks.createRunning(running(id, batchId, 1), List.of(targetId(batchId, 0))));

            TenantId other = new TenantId(UUID.randomUUID());
            assertTrue(rollbacks.find(other, id).isEmpty());
            assertTrue(rollbacks.recentForBatch(other, batchId, 10).isEmpty());
            assertFalse(
                    rollbacks.finish(
                            other, id, BuildReleaseRollbackStatus.SUCCEEDED, 1, 0, null, null, AT.plusSeconds(5)),
                    "another tenant's ending changes nothing");
            assertEquals(
                    BuildReleaseRollbackStatus.RUNNING,
                    rollbacks.find(TENANT, id).orElseThrow().status());
        }
    }

    @Test
    void theHistoryPageCountsAndLimitsInTheEngine(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("rollback.db"))) {
            JdbcBuildReleaseRollbackStore rollbacks = store(fixture);
            UUID batchId = release(fixture);
            for (int index = 0; index < 3; index++) {
                UUID id = UUID.randomUUID();
                assertTrue(rollbacks.createRunning(
                        running(id, batchId, 1, AT.plusSeconds(index)), List.of(targetId(batchId, 0))));
                assertTrue(rollbacks.finish(
                        TENANT, id, BuildReleaseRollbackStatus.SUCCEEDED, 1, 0, null, null, AT.plusSeconds(index + 1)));
            }

            PageResult<BuildReleaseRollback> page = rollbacks.pageRecentForBatch(TENANT, batchId, PageRequest.of(2, 2));

            assertEquals(3, page.total(), "the total is the count the engine answered, not the page size");
            assertEquals(1, page.records().size(), "page two of three rows at two per page holds the last row");
            assertEquals(2, page.pages());
            assertEquals(2, page.current());
        }
    }

    private static JdbcBuildReleaseRollbackStore store(SqliteFixture fixture) {
        return new JdbcBuildReleaseRollbackStore(
                fixture.jdbc(), new TransactionTemplate(new DataSourceTransactionManager(fixture.dataSource())));
    }

    private static BuildReleaseRollback running(UUID id, UUID batchId, int targetCount) {
        return running(id, batchId, targetCount, AT);
    }

    private static BuildReleaseRollback running(UUID id, UUID batchId, int targetCount, Instant requestedAt) {
        return new BuildReleaseRollback(
                id,
                TENANT,
                batchId,
                BuildReleaseRollbackStatus.RUNNING,
                targetCount,
                0,
                0,
                "operator-1",
                requestedAt,
                null,
                null,
                null);
    }

    /** One release with two targets: the batch a rollback hangs under. */
    private static UUID release(SqliteFixture fixture) {
        BuildRun run = seedRun(fixture);
        UUID batchId = UUID.randomUUID();
        JdbcBuildReleaseStore releases = new JdbcBuildReleaseStore(
                fixture.jdbc(), new TransactionTemplate(new DataSourceTransactionManager(fixture.dataSource())));
        BuildRelease first = target(run, batchId, targetId(batchId, 0), TARGET, "apps/one");
        BuildRelease second = target(run, batchId, targetId(batchId, 1), TARGET_TWO, "apps/two");
        BuildReleaseBatch batch = new BuildReleaseBatch(
                batchId,
                TENANT,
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
        assertTrue(releases.createRunning(batch, List.of(first, second)));
        return batchId;
    }

    private static UUID targetId(UUID batchId, int index) {
        return new UUID(batchId.getMostSignificantBits(), batchId.getLeastSignificantBits() + index);
    }

    private static BuildRelease target(BuildRun run, UUID batchId, UUID id, AgentId agent, String path) {
        return new BuildRelease(
                id,
                batchId,
                TENANT,
                run.configId(),
                run.id(),
                BuildReleaseStatus.RUNNING,
                agent,
                "artifacts",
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
        BuildRun queued = runs.createQueued(
                TENANT, UUID.randomUUID(), config.id(), new AgentId(UUID.randomUUID()), "owner-1", AT);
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
