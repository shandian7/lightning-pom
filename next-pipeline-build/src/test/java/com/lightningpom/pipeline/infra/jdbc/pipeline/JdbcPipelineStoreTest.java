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
package com.lightningpom.pipeline.infra.jdbc.pipeline;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.pipeline.PipelineConcurrency;
import com.lightningpom.core.pipeline.PipelineConflictException;
import com.lightningpom.core.pipeline.PipelineDefinitionOptions;
import com.lightningpom.core.pipeline.PipelineFailurePolicy;
import com.lightningpom.core.pipeline.PipelineNotFoundException;
import com.lightningpom.core.pipeline.PipelineParameter;
import com.lightningpom.core.pipeline.PipelineRetry;
import com.lightningpom.core.pipeline.PipelineRunStatus;
import com.lightningpom.core.pipeline.PipelineStageKind;
import com.lightningpom.core.pipeline.PipelineTriggerSource;
import com.lightningpom.pipeline.core.pipeline.PipelineArtifactIndex;
import com.lightningpom.pipeline.core.pipeline.PipelineCancelResult;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinition;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineJson;
import com.lightningpom.pipeline.core.pipeline.PipelineNameTakenException;
import com.lightningpom.pipeline.core.pipeline.PipelineNotificationDelivery;
import com.lightningpom.pipeline.core.pipeline.PipelineNotificationStatus;
import com.lightningpom.pipeline.core.pipeline.PipelineQueueState;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineRunExecution;
import com.lightningpom.pipeline.core.pipeline.PipelineRunIf;
import com.lightningpom.pipeline.core.pipeline.PipelineSimulation;
import com.lightningpom.pipeline.core.pipeline.PipelineStageConfig;
import com.lightningpom.pipeline.core.pipeline.PipelineStageDefinition;
import com.lightningpom.pipeline.core.pipeline.PipelineStageExecution;
import com.lightningpom.pipeline.core.pipeline.PipelineStageOrchestration;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRowRole;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageStatus;
import com.lightningpom.pipeline.core.pipeline.PipelineStageUpstreamArtifact;
import com.lightningpom.pipeline.core.pipeline.PipelineStore;
import com.lightningpom.pipeline.core.pipeline.PipelineSubRunEvent;
import com.lightningpom.pipeline.core.pipeline.PipelineTargetKind;
import com.lightningpom.pipeline.core.pipeline.PipelineTemplate;
import com.lightningpom.platform.infra.jdbc.DatabaseVendor;
import com.lightningpom.platform.infra.jdbc.FlywayMigrator;
import com.lightningpom.platform.infra.jdbc.SqliteFixture;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** SQLite semantic coverage for pipeline persistence; MySQL owns the lock-contention proof. */
class JdbcPipelineStoreTest {

    private static final Instant AT = Instant.parse("2026-11-25T10:00:00Z");
    private static final UUID TENANT = UUID.randomUUID();

    @Test
    void definitionsRunsStagesLogsAndArtifactsRoundTrip(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("pipeline.db"))) {
            PipelineStore store = new JdbcPipelineStore(
                    fixture.jdbc(), DatabaseVendor.SQLITE, new DataSourceTransactionManager(fixture.dataSource()));
            PipelineDefinition definition = definition();
            store.createDefinition(definition);
            assertEquals(
                    1,
                    store.findDefinition(TENANT, definition.id())
                            .orElseThrow()
                            .stages()
                            .size());

            PipelineRun run = store.createRun(definition, run(definition, 1)).run();
            assertEquals(1, run.runNo());
            assertTrue(store.claimRun(TENANT, run.id(), 0, "instance-a", AT.plusSeconds(90), AT));
            assertFalse(store.claimRun(TENANT, run.id(), 0, "instance-b", AT.plusSeconds(90), AT));
            PipelineRun claimed = store.findRun(TENANT, run.id()).orElseThrow();
            assertEquals(1, claimed.fencingToken());

            PipelineStageRun stage = stage(run);
            store.createStage(stage, 1);
            assertTrue(store.startStage(TENANT, stage.id(), 1, AT, AT.plusSeconds(60)));
            store.appendLog(TENANT, run.id(), stage.id(), 1, 1, 1, "{\"seq\":1}\n", 10, AT);
            assertEquals(2, store.findStage(TENANT, stage.id()).orElseThrow().logCursor());
            assertEquals(1, store.logs(TENANT, stage.id(), null, 1, 10).size());

            PipelineArtifactIndex artifact = new PipelineArtifactIndex(
                    UUID.randomUUID(),
                    TENANT,
                    run.id(),
                    stage.id(),
                    UUID.randomUUID(),
                    UUID.randomUUID(),
                    1,
                    UUID.randomUUID(),
                    "artifacts/config/1",
                    "config/1/manifest.txt",
                    "a".repeat(64),
                    1,
                    12,
                    AT.plusSeconds(3600),
                    AT);
            store.createArtifact(artifact, 1);
            assertEquals(
                    artifact.id(), store.artifacts(TENANT, run.id()).getFirst().id());
            assertEquals(1, store.findStage(TENANT, stage.id()).orElseThrow().artifactCount());

            assertTrue(store.finishStage(
                    TENANT, run.id(), stage.id(), 1, PipelineStageStatus.SUCCEEDED, null, null, null, AT));
            assertTrue(store.finishRun(TENANT, run.id(), 1, PipelineRunStatus.SUCCEEDED, null, null, AT));
            assertTrue(store.activeRun(TENANT, definition.id()).isEmpty());
        }
    }

    @Test
    void v2OptionsDependenciesAndFailurePoliciesRoundTrip(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("pipeline-v2.db"))) {
            PipelineStore store = new JdbcPipelineStore(
                    fixture.jdbc(), DatabaseVendor.SQLITE, new DataSourceTransactionManager(fixture.dataSource()));
            PipelineDefinition definition = v2Definition();
            store.createDefinition(definition);

            PipelineDefinition loaded =
                    store.findDefinition(TENANT, definition.id()).orElseThrow();
            assertEquals(definition.options(), loaded.options());
            assertEquals(
                    PipelineFailurePolicy.STOP_BRANCH,
                    loaded.stages().getFirst().failurePolicy());
            assertEquals(
                    definition.stages().getFirst().dependsOn(),
                    loaded.stages().getFirst().dependsOn());
            assertEquals(
                    definition.stages().getFirst().orchestration().retry(),
                    loaded.stages().getFirst().orchestration().retry());
            assertEquals(1, store.definitions(TENANT, null, null, 2, 10, 0).size());
            assertEquals(1, store.countDefinitions(TENANT, null, null, 2));
            assertEquals(0, store.countDefinitions(TENANT, null, null, 1));

            PipelineDefinition updated = new PipelineDefinition(
                    loaded.id(),
                    loaded.tenantId(),
                    loaded.name(),
                    loaded.description(),
                    loaded.enabled(),
                    2,
                    loaded.nextRunNo(),
                    loaded.createdBy(),
                    loaded.createdAt(),
                    loaded.updatedBy(),
                    AT.plusSeconds(1),
                    null,
                    loaded.stages(),
                    loaded.options());
            assertTrue(store.updateDefinition(updated));
            assertEquals(
                    2,
                    store.findDefinition(TENANT, definition.id()).orElseThrow().definitionVersion());
        }
    }

    @Test
    void v2QueuedRunsDoNotOccupyTheConcurrencySlotAndOneKeyCanHoldMultipleActiveRuns(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("v2-slots.db"))) {
            PipelineStore store = new JdbcPipelineStore(
                    fixture.jdbc(), DatabaseVendor.SQLITE, new DataSourceTransactionManager(fixture.dataSource()));
            PipelineDefinition definition = v2Definition();
            store.createDefinition(definition);
            PipelineRun first = store.createRun(definition, v2Run(definition, 1, "deploy-prod"))
                    .run();
            PipelineRun second = store.createRun(definition, v2Run(definition, 2, "deploy-prod"))
                    .run();

            assertNull(first.activeSlot());
            assertNull(second.activeSlot());
            assertEquals(List.of(), activeSlots(fixture));
            assertEquals(
                    1,
                    fixture.jdbc()
                            .queryForObject(
                                    "SELECT COUNT(*) FROM sqlite_master WHERE type = 'index'"
                                            + " AND name = 'uq_pipeline_run_key_active'",
                                    Integer.class));
            assertTrue(store.claimRun(TENANT, first.id(), 0, "instance-a", AT.plusSeconds(90), AT));
            assertTrue(store.claimRun(TENANT, second.id(), 0, "instance-a", AT.plusSeconds(90), AT));
            assertEquals(List.of(1, 2), activeSlots(fixture));
            assertTrue(store.finishRun(TENANT, first.id(), 1, PipelineRunStatus.SUCCEEDED, null, null, AT));
            assertEquals(List.of(2), activeSlots(fixture));
            assertFalse(store.claimRun(TENANT, second.id(), 0, "instance-a", AT.plusSeconds(90), AT));

            PipelineRun third = store.createRun(definition, v2Run(definition, 3, "deploy-prod"))
                    .run();
            assertTrue(store.claimRun(TENANT, third.id(), 0, "instance-a", AT.plusSeconds(90), AT));
            assertEquals(List.of(1, 2), activeSlots(fixture));
        }
    }

    @Test
    void anUnknownRunIsNotClaimable(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("claim-unknown.db"))) {
            PipelineStore store = store(fixture);
            assertFalse(store.claimRun(TENANT, UUID.randomUUID(), 0, "instance-a", AT.plusSeconds(90), AT));
        }
    }

    @Test
    void runPageFiltersOnDefinitionStatusAndCreationWindow(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("run-page.db"))) {
            PipelineStore store = store(fixture);
            PipelineDefinition first = createDefinition(store, definition("first"));
            PipelineDefinition second = createDefinition(store, definition("second"));
            PipelineDefinition third = createDefinition(store, definition("third"));
            PipelineRun finished = createRun(store, first, run(first, 1));
            createRun(store, second, run(second, 1));
            createRun(store, third, run(third, 1));
            assertTrue(store.claimRun(TENANT, finished.id(), 0, "instance-a", AT.plusSeconds(90), AT));
            assertTrue(store.finishRun(
                    TENANT, finished.id(), 1, PipelineRunStatus.SUCCEEDED, null, null, AT.plusSeconds(1)));

            PageRequest page = PageRequest.of(1, 2);
            assertEquals(3, store.runPage(TENANT, null, null, null, null, page).total());
            assertEquals(
                    1, store.runPage(TENANT, first.id(), null, null, null, page).total());
            assertEquals(
                    1,
                    store.runPage(TENANT, null, PipelineRunStatus.SUCCEEDED, null, null, page)
                            .total());
            assertEquals(
                    0,
                    store.runPage(TENANT, second.id(), PipelineRunStatus.SUCCEEDED, null, null, page)
                            .total());
            assertEquals(
                    3,
                    store.runPage(TENANT, null, null, AT.minusSeconds(1), AT.plusSeconds(1), page)
                            .total());
            assertEquals(
                    0,
                    store.runPage(TENANT, null, null, AT.plusSeconds(1), null, page)
                            .total());
            assertEquals(
                    0,
                    store.runPage(TENANT, null, null, null, AT.minusSeconds(1), page)
                            .total());

            var firstPage = store.runPage(TENANT, null, null, null, null, PageRequest.of(1, 2));
            assertEquals(2, firstPage.records().size());
            assertEquals(2, firstPage.pages());
            var secondPage = store.runPage(TENANT, null, null, null, null, PageRequest.of(2, 2));
            assertEquals(1, secondPage.records().size());
            assertEquals(3, secondPage.total());
        }
    }

    @Test
    void activeCountsFollowClaimedRunsAndRunningStages(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("active-counts.db"))) {
            PipelineStore store = store(fixture);
            PipelineDefinition definition = createDefinition(store, v2Definition());
            PipelineRun run = createRun(store, definition, v2Run(definition, 1, "deploy-prod"));
            assertEquals(0, store.countActiveRuns(TENANT));
            assertEquals(0, store.countAllActiveRuns());
            assertEquals(0, store.countActiveStages(TENANT));

            assertTrue(store.claimRun(TENANT, run.id(), 0, "instance-a", AT.plusSeconds(90), AT));
            PipelineStageRun aggregate = graphAggregate(run, "build-app", 3);
            PipelineStageRun attempt = graphAttempt(run, aggregate, 1);
            store.createStage(aggregate, 1);
            store.createStage(attempt, 1);
            assertTrue(store.startStage(TENANT, attempt.id(), 1, AT, AT.plusSeconds(60)));
            assertEquals(1, store.countActiveRuns(TENANT));
            assertEquals(1, store.countActiveRunsByKey(TENANT, "deploy-prod"));
            assertEquals(0, store.countActiveRunsByKey(TENANT, "another-key"));
            assertEquals(1, store.countActiveRunsByDefinition(TENANT, definition.id()));
            assertEquals(1, store.countAllActiveRuns());
            assertEquals(1, store.countActiveStages(TENANT));
            assertEquals(1, store.countActiveStagesByDefinition(TENANT, definition.id()));
            assertEquals(1, store.countAllActiveStages());

            assertTrue(
                    store.finishRun(TENANT, run.id(), 1, PipelineRunStatus.SUCCEEDED, null, null, AT.plusSeconds(2)));
            assertEquals(0, store.countActiveRuns(TENANT));
            assertEquals(0, store.countActiveRunsByKey(TENANT, "deploy-prod"));
            assertEquals(0, store.countActiveRunsByDefinition(TENANT, definition.id()));
            assertEquals(0, store.countAllActiveRuns());
        }
    }

    @Test
    void v2RunQueueOrdersByPriorityBeforeCreationTime(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("v2-run-queue.db"))) {
            PipelineStore store = new JdbcPipelineStore(
                    fixture.jdbc(), DatabaseVendor.SQLITE, new DataSourceTransactionManager(fixture.dataSource()));
            PipelineDefinition definition = v2Definition();
            store.createDefinition(definition);
            PipelineRun low = store.createRun(definition, v2Run(definition, 1, "deploy-low", 5))
                    .run();
            PipelineRun high = store.createRun(definition, v2Run(definition, 2, "deploy-high", 1))
                    .run();
            PipelineRun urgent = store.createRun(definition, v2Run(definition, 3, "deploy-urgent", 0))
                    .run();

            assertEquals(
                    List.of(urgent.id(), high.id(), low.id()),
                    store.queuedRuns(AT, 10).stream().map(PipelineRun::id).toList());
        }
    }

    @Test
    void v2AggregateAttemptsRetriesAndLogsRemainDistinct(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("v2-attempts.db"))) {
            SeededV2Attempt seeded = seedV2Attempt(fixture);
            PipelineStore store = seeded.store();
            PipelineRun run = seeded.run();
            PipelineStageRun aggregate = seeded.aggregate();
            PipelineStageRun first = seeded.first();
            store.appendLog(TENANT, run.id(), first.id(), 1, 1, 1, "first\n", 6, AT);
            assertTrue(store.finishStage(
                    TENANT, run.id(), first.id(), 1, PipelineStageStatus.FAILED, "TIMEOUT", null, null, AT));
            assertTrue(store.updateStageAggregate(
                    TENANT,
                    aggregate.id(),
                    PipelineStageStatus.QUEUED,
                    null,
                    null,
                    null,
                    1,
                    AT.plusSeconds(30),
                    "TIMEOUT",
                    "{}",
                    null,
                    AT));

            PipelineStageRun second = graphAttempt(run, aggregate, 2);
            store.createStage(second, 1);
            assertTrue(store.startStage(TENANT, second.id(), 1, AT.plusSeconds(30), AT.plusSeconds(90)));
            assertTrue(store.updateStageAggregate(
                    TENANT,
                    aggregate.id(),
                    PipelineStageStatus.RUNNING,
                    null,
                    null,
                    null,
                    2,
                    null,
                    "TIMEOUT",
                    "{}",
                    null,
                    AT.plusSeconds(30)));
            store.appendLog(TENANT, run.id(), second.id(), 1, 1, 1, "second\n", 7, AT.plusSeconds(30));

            assertEquals(3, store.stages(TENANT, run.id()).size());
            assertEquals(1, store.logs(TENANT, first.id(), 1, 1, 10).size());
            assertEquals(1, store.logs(TENANT, second.id(), 2, 1, 10).size());
            assertEquals(
                    PipelineStageStatus.RUNNING,
                    store.findStage(TENANT, aggregate.id()).orElseThrow().status());
            assertEquals(
                    2, store.findStage(TENANT, aggregate.id()).orElseThrow().currentAttempt());
        }
    }

    @Test
    void v2UniqueKeysRejectDuplicateAggregateAttemptLogAndArtifact(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("v2-unique.db"))) {
            SeededV2Attempt seeded = seedV2Attempt(fixture);
            PipelineStore store = seeded.store();
            PipelineRun run = seeded.run();
            PipelineStageRun aggregate = seeded.aggregate();
            PipelineStageRun first = seeded.first();
            assertThrows(RuntimeException.class, () -> store.createStage(graphAggregate(run, "build-app", 3), 1));
            assertThrows(RuntimeException.class, () -> store.createStage(graphAttempt(run, aggregate, 1), 1));

            store.appendLog(TENANT, run.id(), first.id(), 1, 1, 1, "first\n", 6, AT);
            assertThrows(
                    RuntimeException.class,
                    () -> store.appendLog(TENANT, run.id(), first.id(), 1, 1, 1, "duplicate\n", 10, AT));
            PipelineArtifactIndex artifact = new PipelineArtifactIndex(
                    UUID.randomUUID(),
                    TENANT,
                    run.id(),
                    first.id(),
                    UUID.randomUUID(),
                    UUID.randomUUID(),
                    1,
                    UUID.randomUUID(),
                    "artifacts/config/1",
                    "config/1/manifest.txt",
                    "a".repeat(64),
                    1,
                    1,
                    AT.plusSeconds(3600),
                    AT,
                    1);
            store.createArtifact(artifact, 1);
            assertThrows(
                    RuntimeException.class,
                    () -> store.createArtifact(
                            new PipelineArtifactIndex(
                                    UUID.randomUUID(),
                                    TENANT,
                                    run.id(),
                                    first.id(),
                                    UUID.randomUUID(),
                                    UUID.randomUUID(),
                                    1,
                                    UUID.randomUUID(),
                                    artifact.artifactRoot(),
                                    artifact.manifestPath(),
                                    "b".repeat(64),
                                    1,
                                    1,
                                    AT.plusSeconds(3600),
                                    AT,
                                    1),
                            1));
        }
    }

    @Test
    void mappedStageOutputsRequireAnActiveAttemptAndCurrentRunFence(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("active-stage-outputs.db"))) {
            PipelineStore store = store(fixture);
            PipelineDefinition definition = createDefinition(store, v2Definition());
            PipelineRun run = createRun(store, definition, v2Run(definition, 1, "deploy-prod"));
            assertTrue(store.claimRun(TENANT, run.id(), 0, "instance-a", AT.plusSeconds(90), AT));
            PipelineStageRun aggregate = graphAggregate(run, "build-app", 3);
            PipelineStageRun attempt = graphAttempt(run, aggregate, 1);
            store.createStage(aggregate, 1);
            store.createStage(attempt, 1);
            assertTrue(store.queueStage(
                    TENANT,
                    attempt.id(),
                    PipelineQueueState.WAITING,
                    AT,
                    AT.plusSeconds(60),
                    "claim",
                    AT.plusSeconds(30),
                    AT));

            assertTrue(store.setStageOutputsIfActive(TENANT, run.id(), attempt.id(), 1, "{\"ok\":true}", AT));
            assertFalse(store.setStageOutputsIfActive(TENANT, run.id(), attempt.id(), 0, "{\"stale\":true}", AT));
            assertTrue(store.startStage(TENANT, attempt.id(), 1, AT, AT.plusSeconds(60)));
            assertTrue(store.finishStage(
                    TENANT,
                    run.id(),
                    attempt.id(),
                    1,
                    PipelineStageStatus.SUCCEEDED,
                    null,
                    null,
                    null,
                    AT.plusSeconds(1)));
            assertFalse(store.setStageOutputsIfActive(
                    TENANT, run.id(), attempt.id(), 1, "{\"late\":true}", AT.plusSeconds(2)));
            assertEquals(
                    "{\"ok\":true}",
                    store.findStage(TENANT, attempt.id())
                            .orElseThrow()
                            .execution()
                            .outputsJson());
        }
    }

    @Test
    void v2PauseResumeTimeoutAndStageGraphStateRoundTrip(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("v2-state.db"))) {
            PipelineStore store = store(fixture);
            PipelineDefinition definition = createDefinition(store, v2Definition());
            PipelineRun run = createRun(store, definition, v2Run(definition, 1, "deploy-prod"));
            assertTrue(store.claimRun(TENANT, run.id(), 0, "instance-a", AT.plusSeconds(90), AT));
            assertTrue(store.pauseRun(TENANT, run.id(), 1, AT));
            PipelineRun paused = store.findRun(TENANT, run.id()).orElseThrow();
            assertEquals(PipelineRunStatus.PAUSED, paused.status());
            assertNull(paused.leaseExpiresAt());
            assertTrue(store.resumeRun(TENANT, run.id(), 1, AT.plusSeconds(90), AT));

            PipelineStageRun aggregate = graphAggregate(run, "build-app", 3);
            PipelineStageRun first = graphAttempt(run, aggregate, 1);
            store.createStage(aggregate, 1);
            store.createStage(first, 1);
            assertTrue(store.queueStage(
                    TENANT,
                    first.id(),
                    PipelineQueueState.WAITING,
                    AT,
                    AT.plusSeconds(60),
                    "claim",
                    AT.plusSeconds(30),
                    AT));
            assertEquals(
                    "claim",
                    store.findStage(TENANT, first.id())
                            .orElseThrow()
                            .execution()
                            .claimToken());
            assertTrue(store.setStageGraphState(TENANT, aggregate.id(), "TRUE", "ALL", AT));
            assertTrue(store.setStageOutputs(TENANT, first.id(), "{\"ok\":true}", AT));
            assertTrue(store.startStage(TENANT, first.id(), 1, AT, AT.plusSeconds(60)));
            assertTrue(store.waitStageApproval(TENANT, run.id(), first.id(), 1, AT.plusSeconds(600), AT));
            assertEquals(
                    PipelineStageStatus.WAITING_APPROVAL,
                    store.findStage(TENANT, aggregate.id()).orElseThrow().status());

            assertTrue(store.requestRunTimeout(TENANT, run.id(), AT.plusSeconds(1), AT));
            PipelineRun timedOut = store.findRun(TENANT, run.id()).orElseThrow();
            assertEquals(PipelineRunStatus.CANCELLING, timedOut.status());
            assertEquals("RUN_TIMEOUT", timedOut.errorCode());
            PipelineStageRun second = graphAttempt(run, aggregate, 2);
            store.createStage(second, 1);
            assertEquals(
                    second.id(),
                    store.findStage(TENANT, second.id()).orElseThrow().id());
        }
    }

    @Test
    void activeSlotAndIdempotencyAreDatabaseConstraints(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("conflict.db"))) {
            PipelineStore store = new JdbcPipelineStore(
                    fixture.jdbc(), DatabaseVendor.SQLITE, new DataSourceTransactionManager(fixture.dataSource()));
            PipelineDefinition definition = definition();
            store.createDefinition(definition);
            PipelineRun first = store.createRun(definition, run(definition, 1)).run();
            TransactionTemplate transactions =
                    new TransactionTemplate(new DataSourceTransactionManager(fixture.dataSource()));
            assertThrows(
                    PipelineConflictException.class,
                    () -> transactions.executeWithoutResult(status -> store.createRun(definition, run(definition, 1))));
            assertEquals(
                    first.id(),
                    store.activeRun(TENANT, definition.id()).orElseThrow().id());
            assertTrue(store.finishRun(TENANT, first.id(), 0, PipelineRunStatus.CANCELLED, null, null, AT));
            PipelineRun second = store.createRun(definition, run(definition, 1)).run();
            assertEquals(2, second.runNo(), "a failed insert rolls its run number back with the transaction");
        }
    }

    @Test
    void softDeleteAndRunCreationCannotPassEachOther(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("delete-race.db"))) {
            PipelineStore store = new JdbcPipelineStore(
                    fixture.jdbc(), DatabaseVendor.SQLITE, new DataSourceTransactionManager(fixture.dataSource()));
            PipelineDefinition definition = definition();
            store.createDefinition(definition);
            PipelineRun active = store.createRun(definition, run(definition, 1)).run();

            assertFalse(store.softDeleteDefinition(TENANT, definition.id(), AT.plusSeconds(1)));
            assertTrue(store.findDefinition(TENANT, definition.id()).isPresent());
            assertTrue(store.finishRun(
                    TENANT, active.id(), 0, PipelineRunStatus.CANCELLED, null, null, AT.plusSeconds(2)));
            assertTrue(store.softDeleteDefinition(TENANT, definition.id(), AT.plusSeconds(3)));
            assertThrows(PipelineNotFoundException.class, () -> store.createRun(definition, run(definition, 1)));
        }
    }

    @Test
    void v122UpgradePreservesPipelineChildrenAndNullsDeletedDefinitions(@TempDir Path dir) {
        HikariConfig config = new HikariConfig();
        config.setDriverClassName("org.sqlite.JDBC");
        config.setJdbcUrl("jdbc:sqlite:" + dir.resolve("v122.db").toAbsolutePath());
        config.setMaximumPoolSize(1);
        try (HikariDataSource dataSource = new HikariDataSource(config)) {
            JdbcTemplate jdbc = new JdbcTemplate(dataSource);
            jdbc.execute("PRAGMA foreign_keys=ON");
            Flyway.configure()
                    .dataSource(dataSource)
                    .locations("classpath:db/migration/sqlite")
                    .target("129")
                    .load()
                    .migrate();
            PipelineStore store =
                    new JdbcPipelineStore(jdbc, DatabaseVendor.SQLITE, new DataSourceTransactionManager(dataSource));
            PipelineDefinition definition = definition();
            store.createDefinition(definition);
            PipelineRun run = store.createRun(definition, run(definition, 1)).run();
            PipelineStageRun stage = stage(run);
            store.createStage(stage, 0);
            UUID definitionStageId = definition.stages().getFirst().id();
            jdbc.update(
                    "UPDATE pipeline_stage_run SET stage_definition_id = ? WHERE tenant_id = ? AND id = ?",
                    definitionStageId.toString(),
                    TENANT.toString(),
                    stage.id().toString());
            store.appendLog(TENANT, run.id(), stage.id(), 0, 1, 1, "{\"seq\":1}\n", 10, AT);
            store.createArtifact(
                    new PipelineArtifactIndex(
                            UUID.randomUUID(),
                            TENANT,
                            run.id(),
                            stage.id(),
                            UUID.randomUUID(),
                            UUID.randomUUID(),
                            1,
                            UUID.randomUUID(),
                            "artifacts/config/1",
                            "config/1/manifest.txt",
                            "a".repeat(64),
                            1,
                            12,
                            AT.plusSeconds(3600),
                            AT),
                    0);
            jdbc.update(
                    "INSERT INTO pipeline_notification_delivery (tenant_id, id, stage_run_id, channel_id, status,"
                            + " attempts, next_attempt_at_epoch_millis, created_at_epoch_millis, updated_at_epoch_millis)"
                            + " VALUES (?, ?, ?, ?, 'PENDING', 0, ?, ?, ?)",
                    TENANT.toString(),
                    UUID.randomUUID().toString(),
                    stage.id().toString(),
                    UUID.randomUUID().toString(),
                    AT.toEpochMilli(),
                    AT.toEpochMilli(),
                    AT.toEpochMilli());

            new FlywayMigrator(dataSource);

            assertEquals(
                    1,
                    jdbc.queryForObject(
                            "SELECT COUNT(*) FROM pipeline_stage_run WHERE tenant_id = ? AND id = ?",
                            Integer.class,
                            TENANT.toString(),
                            stage.id().toString()));
            assertEquals(
                    1,
                    jdbc.queryForObject(
                            "SELECT COUNT(*) FROM pipeline_artifact_index WHERE tenant_id = ? AND stage_run_id = ?",
                            Integer.class,
                            TENANT.toString(),
                            stage.id().toString()));
            assertEquals(
                    1,
                    jdbc.queryForObject(
                            "SELECT COUNT(*) FROM pipeline_stage_log_chunk WHERE tenant_id = ? AND stage_run_id = ?",
                            Integer.class,
                            TENANT.toString(),
                            stage.id().toString()));
            assertEquals(
                    1,
                    jdbc.queryForObject(
                            "SELECT COUNT(*) FROM pipeline_notification_delivery WHERE tenant_id = ? AND stage_run_id = ?",
                            Integer.class,
                            TENANT.toString(),
                            stage.id().toString()));
            jdbc.update(
                    "DELETE FROM pipeline_stage_definition WHERE tenant_id = ? AND id = ?",
                    TENANT.toString(),
                    definitionStageId.toString());
            assertNull(jdbc.queryForObject(
                    "SELECT stage_definition_id FROM pipeline_stage_run WHERE tenant_id = ? AND id = ?",
                    String.class,
                    TENANT.toString(),
                    stage.id().toString()));
            assertNull(jdbc.queryForObject(
                    "SELECT send_started_at_epoch_millis FROM pipeline_notification_delivery"
                            + " WHERE tenant_id = ? AND stage_run_id = ?",
                    Long.class,
                    TENANT.toString(),
                    stage.id().toString()));
        }
    }

    @Test
    void v128UpgradeBackfillsV1DefinitionsStagesAndTemplates(@TempDir Path dir) {
        HikariConfig config = new HikariConfig();
        config.setDriverClassName("org.sqlite.JDBC");
        config.setJdbcUrl("jdbc:sqlite:" + dir.resolve("v128.db").toAbsolutePath());
        config.setMaximumPoolSize(1);
        try (HikariDataSource dataSource = new HikariDataSource(config)) {
            JdbcTemplate jdbc = new JdbcTemplate(dataSource);
            jdbc.execute("PRAGMA foreign_keys=ON");
            Flyway.configure()
                    .dataSource(dataSource)
                    .locations("classpath:db/migration/sqlite")
                    .target("127")
                    .load()
                    .migrate();
            UUID definitionId = UUID.randomUUID();
            UUID stageId = UUID.randomUUID();
            UUID templateId = UUID.randomUUID();
            PipelineStageConfig stageConfig = PipelineStageConfig.build(UUID.randomUUID());
            jdbc.update(
                    "INSERT INTO pipeline_definition (tenant_id, id, name, description, enabled, definition_version,"
                            + " next_run_no, created_by, created_at_epoch_millis, updated_by, updated_at_epoch_millis)"
                            + " VALUES (?, ?, ?, '', 1, 1, 1, 'owner', ?, 'owner', ?)",
                    TENANT.toString(),
                    definitionId.toString(),
                    "legacy",
                    AT.toEpochMilli(),
                    AT.toEpochMilli());
            jdbc.update(
                    "INSERT INTO pipeline_stage_definition (tenant_id, id, definition_id, stage_key, kind, position_index,"
                            + " config_version, config_json, failure_policy, run_if, timeout_seconds, enabled,"
                            + " created_at_epoch_millis, updated_at_epoch_millis)"
                            + " VALUES (?, ?, ?, 'build', 'BUILD', 0, 1, ?, 'STOP', 'ON_SUCCESS', 60, 1, ?, ?)",
                    TENANT.toString(),
                    stageId.toString(),
                    definitionId.toString(),
                    PipelineJson.writeConfig(stageConfig),
                    AT.toEpochMilli(),
                    AT.toEpochMilli());
            jdbc.update(
                    "INSERT INTO pipeline_template (tenant_id, id, name, description, template_version, stages_json,"
                            + " created_by, updated_by, created_at_epoch_millis, updated_at_epoch_millis)"
                            + " VALUES (?, ?, 'legacy-template', '', 1, '[]', 'owner', 'owner', ?, ?)",
                    TENANT.toString(),
                    templateId.toString(),
                    AT.toEpochMilli(),
                    AT.toEpochMilli());

            new FlywayMigrator(dataSource);

            PipelineStore store =
                    new JdbcPipelineStore(jdbc, DatabaseVendor.SQLITE, new DataSourceTransactionManager(dataSource));
            PipelineDefinition loaded =
                    store.findDefinition(TENANT, definitionId).orElseThrow();
            assertEquals(PipelineDefinitionOptions.v1Defaults(), loaded.options());
            assertTrue(loaded.stages().getFirst().dependsOn().isEmpty());
            assertEquals(
                    PipelineStageOrchestration.empty(),
                    loaded.stages().getFirst().orchestration());
            PipelineTemplate template =
                    new JdbcPipelineTemplateStore(jdbc).find(TENANT, templateId).orElseThrow();
            assertEquals(PipelineDefinitionOptions.v1Defaults(), template.options());
        }
    }

    @Test
    void simulationResultsExpireAtTheirDeadline(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("simulation-expiry.db"))) {
            PipelineStore pipelines = new JdbcPipelineStore(
                    fixture.jdbc(), DatabaseVendor.SQLITE, new DataSourceTransactionManager(fixture.dataSource()));
            PipelineDefinition definition = definition("simulation-owner");
            pipelines.createDefinition(definition);
            JdbcPipelineSimulationStore simulations = new JdbcPipelineSimulationStore(fixture.jdbc());
            simulations.save(new PipelineSimulation(
                    TENANT, UUID.randomUUID(), definition.id(), "{}", "{}", AT.minusSeconds(1), AT));
            simulations.save(new PipelineSimulation(
                    TENANT, UUID.randomUUID(), definition.id(), "{}", "{}", AT, AT.plusSeconds(1)));

            assertEquals(1, simulations.deleteExpired(AT));
            assertEquals(
                    1,
                    fixture.jdbc()
                            .queryForObject(
                                    "SELECT COUNT(*) FROM pipeline_simulation WHERE tenant_id = ?",
                                    Integer.class,
                                    TENANT.toString()));
        }
    }

    @Test
    void subRunEventsAreDeduplicatedClaimedByCasAndReclaimedAfterLeaseExpiry(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("subrun-events.db"))) {
            PipelineStore pipelines = new JdbcPipelineStore(
                    fixture.jdbc(), DatabaseVendor.SQLITE, new DataSourceTransactionManager(fixture.dataSource()));
            PipelineDefinition parentDefinition = definition("event-parent");
            PipelineDefinition childDefinition = definition("event-child");
            pipelines.createDefinition(parentDefinition);
            pipelines.createDefinition(childDefinition);
            PipelineRun parent = pipelines
                    .createRun(parentDefinition, run(parentDefinition, 1))
                    .run();
            PipelineRun child = pipelines
                    .createRun(childDefinition, run(childDefinition, 1))
                    .run();
            PipelineStageRun parentStage = stage(parent);
            pipelines.createStage(parentStage, 0);
            JdbcPipelineSubRunEventStore events = new JdbcPipelineSubRunEventStore(fixture.jdbc());
            PipelineSubRunEvent event = new PipelineSubRunEvent(
                    TENANT,
                    UUID.randomUUID(),
                    parent.id(),
                    parentStage.id(),
                    child.id(),
                    PipelineSubRunEvent.State.PENDING,
                    "{}",
                    null,
                    null,
                    null,
                    AT);

            assertTrue(events.create(event));
            assertFalse(events.create(event));
            assertEquals(1, events.due(AT, 10).size());
            assertTrue(events.claim(TENANT, event.id(), "first", AT.plusSeconds(10), AT));
            assertFalse(events.claim(TENANT, event.id(), "second", AT.plusSeconds(20), AT));
            assertTrue(events.due(AT, 10).isEmpty());
            assertEquals(1, events.due(AT.plusSeconds(11), 10).size());
            assertTrue(events.claim(TENANT, event.id(), "second", AT.plusSeconds(30), AT.plusSeconds(11)));
            assertFalse(events.applied(TENANT, event.id(), "first", AT.plusSeconds(12)));
            assertTrue(events.applied(TENANT, event.id(), "second", AT.plusSeconds(12)));
            assertTrue(events.due(AT.plusSeconds(31), 10).isEmpty());
        }
    }

    @Test
    void v131UpgradeBackfillsExistingDefinitionsAndPreservesStages(@TempDir Path dir) {
        HikariConfig config = new HikariConfig();
        config.setDriverClassName("org.sqlite.JDBC");
        config.setJdbcUrl("jdbc:sqlite:" + dir.resolve("v131.db").toAbsolutePath());
        config.setMaximumPoolSize(1);
        try (HikariDataSource dataSource = new HikariDataSource(config)) {
            JdbcTemplate jdbc = new JdbcTemplate(dataSource);
            jdbc.execute("PRAGMA foreign_keys=ON");
            Flyway.configure()
                    .dataSource(dataSource)
                    .locations("classpath:db/migration/sqlite")
                    .target("130")
                    .load()
                    .migrate();
            PipelineStore store =
                    new JdbcPipelineStore(jdbc, DatabaseVendor.SQLITE, new DataSourceTransactionManager(dataSource));
            PipelineDefinition definition = definition();
            store.createDefinition(definition);

            new FlywayMigrator(dataSource);

            assertEquals(
                    1,
                    jdbc.queryForObject(
                            "SELECT COUNT(*) FROM pipeline_definition_revision WHERE tenant_id = ? AND definition_id = ?"
                                    + " AND version = 1",
                            Integer.class,
                            TENANT.toString(),
                            definition.id().toString()));
            assertEquals(
                    definition.stages().getFirst().stageKey(),
                    jdbc.queryForObject(
                            "SELECT json_extract(definition_json, '$.stages[0].stageKey')"
                                    + " FROM pipeline_definition_revision WHERE tenant_id = ? AND definition_id = ?",
                            String.class,
                            TENANT.toString(),
                            definition.id().toString()));
            assertEquals(
                    1,
                    store.findDefinition(TENANT, definition.id())
                            .orElseThrow()
                            .stages()
                            .size());
        }
    }

    @Test
    void cancellationRequiresMatchingTokenAndConfirmedDescendants(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("cancel.db"))) {
            SeededStage seeded = seedRunningStage(fixture);
            PipelineStore store = seeded.store();
            PipelineRun run = seeded.run();
            PipelineStageRun stage = seeded.stage();
            assertTrue(store.requestStageCancel(TENANT, stage.id(), "token", AT));
            assertFalse(store.acknowledgeStageCancel(
                    TENANT, run.id(), stage.id(), 1, "wrong", PipelineCancelResult.EXITED, true, false, AT));
            assertTrue(store.acknowledgeStageCancel(
                    TENANT, run.id(), stage.id(), 1, "token", PipelineCancelResult.EXITED, false, false, AT));
            PipelineStageRun stopped = store.findStage(TENANT, stage.id()).orElseThrow();
            assertEquals(PipelineStageStatus.ABNORMAL, stopped.status());
            assertEquals(PipelineCancelResult.EXITED, stopped.cancelAckResult());
            assertEquals("CANCEL_TIMEOUT", stopped.errorCode());

            PipelineStageRun unreachable = stage(run, "script");
            store.createStage(unreachable, 1);
            assertTrue(store.startStage(TENANT, unreachable.id(), 1, AT, AT.plusSeconds(60)));
            assertTrue(store.requestStageCancel(TENANT, unreachable.id(), "unreachable-token", AT));
            assertTrue(store.acknowledgeStageCancel(
                    TENANT,
                    run.id(),
                    unreachable.id(),
                    1,
                    "unreachable-token",
                    PipelineCancelResult.UNREACHABLE,
                    true,
                    false,
                    AT));
            PipelineStageRun lost = store.findStage(TENANT, unreachable.id()).orElseThrow();
            assertEquals(PipelineStageStatus.ABNORMAL, lost.status());
            assertEquals(PipelineCancelResult.UNREACHABLE, lost.cancelAckResult());
            assertEquals("CANCEL_UNREACHABLE", lost.errorCode());
        }
    }

    @Test
    void aReportedBuildResolvesItsStageAndALateAckNeverRewritesTheVerdict(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("activity.db"))) {
            SeededStage seeded = seedRunningStage(fixture);
            PipelineStore store = seeded.store();
            PipelineRun run = seeded.run();
            PipelineStageRun stage = seeded.stage();
            UUID buildRunId = UUID.randomUUID();
            assertTrue(store.linkStage(
                    TENANT, stage.id(), 1, buildRunId, null, null, null, null, UUID.randomUUID(), null, AT));

            // The runner names the build it was handed; the stage row is what turns that back into a stage.
            assertEquals(
                    stage.id(),
                    store.findStageByBuildRun(TENANT, buildRunId).orElseThrow().id());
            assertTrue(store.findStageByBuildRun(TENANT, UUID.randomUUID()).isEmpty());
            assertTrue(store.findStageByCommandId(TENANT, "no-such-command").isEmpty());

            // The platform writes the run off while the process is still alive on the machine.
            assertTrue(store.finishRun(TENANT, run.id(), 1, PipelineRunStatus.ABNORMAL, "STALE_LEASE", null, AT));
            assertTrue(store.recordLateCancelAck(
                    TENANT, run.id(), stage.id(), 1, "late-token", PipelineCancelResult.EXITED, AT.plusSeconds(5)));

            PipelineStageRun after = store.findStage(TENANT, stage.id()).orElseThrow();
            assertEquals(PipelineStageStatus.RUNNING, after.status(), "a late answer never moves the stage");
            assertEquals(PipelineCancelResult.EXITED, after.cancelAckResult());
            assertEquals("late-token", after.cancelAckToken());
            // One answer per attempt: a repeated frame is not a second confirmation.
            assertFalse(store.recordLateCancelAck(
                    TENANT, run.id(), stage.id(), 1, "late-token", PipelineCancelResult.EXITED, AT.plusSeconds(6)));
        }
    }

    @Test
    void everyReadAndWritePathRoundTrips(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("lifecycle.db"))) {
            PipelineStore store = new JdbcPipelineStore(
                    fixture.jdbc(), DatabaseVendor.SQLITE, new DataSourceTransactionManager(fixture.dataSource()));
            PipelineDefinition definition = definition();
            store.createDefinition(definition);
            assertThrows(PipelineNameTakenException.class, () -> store.createDefinition(definition()));

            assertEquals(1, store.definitions(TENANT, "rele", true, null, 10, 0).size());
            assertEquals(1, store.countDefinitions(TENANT, "rele", true, null));
            assertEquals(0, store.countDefinitions(TENANT, "nothing-matches", null, null));
            assertEquals(
                    definition.id(),
                    store.findDefinitionByName(TENANT, definition.name())
                            .orElseThrow()
                            .id());

            // A full update replaces the stage rows and moves the version; the old definition row keeps its id.
            PipelineDefinition updated = new PipelineDefinition(
                    definition.id(),
                    TENANT,
                    definition.name(),
                    "edited",
                    false,
                    2,
                    definition.nextRunNo(),
                    definition.createdBy(),
                    definition.createdAt(),
                    "editor",
                    AT.plusSeconds(10),
                    null,
                    List.of(
                            stageDefinition(definition.id(), "build-app", 0),
                            stageDefinition(definition.id(), "notify", 1)));
            assertTrue(store.updateDefinition(updated));
            PipelineDefinition reread =
                    store.findDefinition(TENANT, definition.id()).orElseThrow();
            assertEquals(2, reread.definitionVersion());
            assertEquals(2, reread.stages().size());

            assertTrue(store.setDefinitionEnabled(TENANT, definition.id(), true, AT.plusSeconds(11)));

            PipelineRun first = store.createRun(definition, run(definition, 1)).run();
            assertTrue(store.claimRun(TENANT, first.id(), 0, "instance-a", AT.plusSeconds(90), AT));
            assertTrue(store.heartbeatRun(TENANT, first.id(), 1, "instance-a", AT.plusSeconds(120), AT.plusSeconds(5)));
            assertEquals(1, store.activeRuns(0, null, 200).size());
            assertTrue(
                    store.finishRun(TENANT, first.id(), 1, PipelineRunStatus.SUCCEEDED, null, null, AT.plusSeconds(6)));

            PipelineRun second = store.createRun(definition, withIdempotency(run(definition, 1), "key-1"))
                    .run();
            assertTrue(store.claimRun(TENANT, second.id(), 0, "instance-a", AT.plusSeconds(90), AT));
            assertEquals(
                    second.id(),
                    store.findRunByIdempotency(TENANT, definition.id(), "key-1")
                            .orElseThrow()
                            .id());
            assertEquals(
                    2,
                    store.runHistory(TENANT, definition.id(), null, 10)
                            .records()
                            .size());
            assertEquals(
                    1,
                    store.runHistory(TENANT, definition.id(), second.runNo(), 10)
                            .records()
                            .size());

            PipelineStageRun stage = stage(second);
            store.createStage(stage, 1);
            assertTrue(store.startStage(TENANT, stage.id(), 1, AT, AT.minusSeconds(1)));
            assertEquals(1, store.dueStages(AT).size());
            assertTrue(store.requestRunCancel(TENANT, second.id(), AT.plusSeconds(60), AT));
            assertTrue(store.requestStageCancel(TENANT, stage.id(), "cancel-1", AT));
            assertEquals(1, store.runsAwaitingCancelAck().size());

            store.appendLog(TENANT, second.id(), stage.id(), 1, 1, 1, "{\"seq\":1}\n", 10, AT);
            assertTrue(store.updateBuildLogCursor(TENANT, stage.id(), 1, 7, AT));
            assertTrue(store.markLogTruncated(TENANT, stage.id(), 1, AT));
            assertTrue(store.findStage(TENANT, stage.id()).orElseThrow().logTruncated());
            assertEquals(1, store.collectLogs(AT.plusSeconds(1)));

            PipelineNotificationDelivery delivery = new PipelineNotificationDelivery(
                    UUID.randomUUID(),
                    TENANT,
                    stage.id(),
                    UUID.randomUUID(),
                    null,
                    PipelineNotificationStatus.PENDING,
                    0,
                    AT,
                    null,
                    null,
                    AT,
                    AT);
            store.createNotification(delivery, 1);
            assertEquals(1, store.dueNotifications(AT.plusSeconds(1), 10).size());
            // Two instances holding the same due row: exactly one claim moves it.
            assertTrue(store.claimNotification(TENANT, delivery.id(), AT, AT.plusSeconds(30), 1));
            assertFalse(store.claimNotification(TENANT, delivery.id(), AT, AT.plusSeconds(30), 1));
            PipelineNotificationDelivery sent = new PipelineNotificationDelivery(
                    delivery.id(),
                    TENANT,
                    stage.id(),
                    delivery.channelId(),
                    delivery.sendStartedAt(),
                    PipelineNotificationStatus.SENT,
                    1,
                    null,
                    AT.plusSeconds(2),
                    null,
                    AT,
                    AT.plusSeconds(2));
            assertTrue(store.updateNotification(sent, 1));

            PipelineArtifactIndex artifact = new PipelineArtifactIndex(
                    UUID.randomUUID(),
                    TENANT,
                    second.id(),
                    stage.id(),
                    UUID.randomUUID(),
                    UUID.randomUUID(),
                    1,
                    UUID.randomUUID(),
                    "artifacts/config/1",
                    "config/1/manifest.txt",
                    "a".repeat(64),
                    1,
                    12,
                    AT.plusSeconds(3600),
                    AT);
            store.createArtifact(artifact, 1);
            assertEquals(
                    artifact.id(),
                    store.artifact(TENANT, artifact.id()).orElseThrow().id());
        }
    }

    private static PipelineStageDefinition stageDefinition(UUID definitionId, String key, int position) {
        PipelineStageConfig config = PipelineStageConfig.build(UUID.randomUUID());
        return new PipelineStageDefinition(
                UUID.randomUUID(),
                TENANT,
                definitionId,
                key,
                PipelineStageKind.BUILD,
                position,
                1,
                config,
                PipelineJson.writeConfig(config),
                PipelineFailurePolicy.STOP,
                PipelineRunIf.ON_SUCCESS,
                600,
                true,
                null,
                AT,
                AT.plusSeconds(10));
    }

    private static PipelineRun withIdempotency(PipelineRun run, String key) {
        return new PipelineRun(
                run.id(),
                run.tenantId(),
                run.definitionId(),
                run.definitionVersion(),
                run.definitionSnapshotJson(),
                run.runNo(),
                run.status(),
                run.triggerSource(),
                run.triggeredBy(),
                key,
                run.rerunOf(),
                run.cancelRequestedAt(),
                run.cancelDeadlineAt(),
                run.startedAt(),
                run.endedAt(),
                run.errorCode(),
                run.errorMessage(),
                run.leaseOwnerInstanceId(),
                run.leaseExpiresAt(),
                run.heartbeatAt(),
                run.fencingToken(),
                run.createdAt(),
                run.updatedAt());
    }

    @Test
    void aStageOnlyMovesWhereTheStateTableAllows(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("transitions.db"))) {
            PipelineStore store = store(fixture);
            PipelineDefinition definition = createDefinition(store, definition());
            PipelineRun run = createRun(store, definition, run(definition, 1));
            store.claimRun(TENANT, run.id(), 0, "instance-a", AT.plusSeconds(90), AT);

            PipelineStageRun running = stage(run);
            store.createStage(running, 1);
            assertTrue(store.startStage(TENANT, running.id(), 1, AT, AT.plusSeconds(60)));

            // RUNNING -> WAITING_APPROVAL is not in the table (only a queued stage can wait for an approval),
            // and the storage layer now says so rather than trusting a caller that loaded the row before it
            // moved.
            assertFalse(store.finishStage(
                    TENANT, run.id(), running.id(), 1, PipelineStageStatus.WAITING_APPROVAL, null, null, null, AT));
            assertTrue(store.finishStage(
                    TENANT, run.id(), running.id(), 1, PipelineStageStatus.SUCCEEDED, null, null, null, AT));
            // A terminal row cannot be moved again, whichever target is asked for.
            assertFalse(store.finishStage(
                    TENANT, run.id(), running.id(), 1, PipelineStageStatus.FAILED, null, null, null, AT));

            // A stage whose references are gone fails before it starts: QUEUED -> FAILED is a legal move.
            PipelineStageRun queued = stage(run, "notify");
            store.createStage(queued, 1);
            assertTrue(store.finishStage(
                    TENANT, run.id(), queued.id(), 1, PipelineStageStatus.FAILED, "REFERENCE_GONE", null, null, AT));
        }
    }

    @Test
    void notificationDeliveryKeepsActualDeadState(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("notify.db"))) {
            NotificationSeed seeded = seedNotification(fixture);
            PipelineStore store = seeded.store();
            PipelineStageRun stage = seeded.stage();
            PipelineNotificationDelivery delivery = seeded.delivery();
            PipelineNotificationDelivery dead = new PipelineNotificationDelivery(
                    delivery.id(),
                    TENANT,
                    stage.id(),
                    delivery.channelId(),
                    delivery.sendStartedAt(),
                    PipelineNotificationStatus.DEAD,
                    3,
                    null,
                    AT,
                    "timeout",
                    AT,
                    AT);
            assertTrue(store.updateNotification(dead, 0));
            assertEquals(
                    PipelineNotificationStatus.DEAD,
                    store.notification(TENANT, delivery.id()).orElseThrow().status());
        }
    }

    @Test
    void notificationClaimAllowsOneSenderAndRejectsAStaleResult(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("notify-claim.db"))) {
            NotificationSeed seeded = seedNotification(fixture);
            PipelineStore store = seeded.store();
            PipelineStageRun stage = seeded.stage();
            PipelineNotificationDelivery delivery = seeded.delivery();
            Instant firstClaim = AT.plusSeconds(30);
            Instant staleClaim = AT.plusSeconds(60);

            assertFalse(store.claimNotification(TENANT, delivery.id(), AT, staleClaim, 99));
            assertTrue(store.claimNotification(TENANT, delivery.id(), AT, firstClaim, 0));
            assertFalse(store.claimNotification(TENANT, delivery.id(), AT, staleClaim, 0));
            PipelineNotificationDelivery sent = new PipelineNotificationDelivery(
                    delivery.id(),
                    TENANT,
                    stage.id(),
                    delivery.channelId(),
                    delivery.sendStartedAt(),
                    PipelineNotificationStatus.SENT,
                    1,
                    null,
                    AT,
                    "ok",
                    AT,
                    AT);
            assertFalse(store.updateNotification(sent, 0, staleClaim, 0));
            assertTrue(store.updateNotification(sent, 0, firstClaim, 0));
        }
    }

    @Test
    void aSubmittedNotificationKeepsItsRealResultAfterRunCancellation(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("notify-cancel.db"))) {
            PipelineStore store = store(fixture);
            PipelineDefinition definition = createDefinition(store, definition());
            PipelineRun run = createRun(store, definition, run(definition, 1));
            PipelineStageRun stage = stage(run);
            store.createStage(stage, 0);
            assertTrue(store.startStage(TENANT, stage.id(), 0, AT, AT.plusSeconds(60)));
            PipelineNotificationDelivery delivery = new PipelineNotificationDelivery(
                    UUID.randomUUID(),
                    TENANT,
                    stage.id(),
                    UUID.randomUUID(),
                    null,
                    PipelineNotificationStatus.PENDING,
                    0,
                    AT,
                    null,
                    null,
                    AT,
                    AT);
            store.createNotification(delivery, 0);
            Instant claimUntil = AT.plusSeconds(30);
            Instant startedAt = AT.plusSeconds(1);
            assertTrue(store.claimNotification(TENANT, delivery.id(), AT, claimUntil, 0));
            assertTrue(store.markNotificationSendStarted(TENANT, delivery.id(), claimUntil, 0, startedAt, 0));
            assertTrue(store.dueNotifications(AT.plusSeconds(2), 10).isEmpty());

            assertTrue(store.requestRunCancel(TENANT, run.id(), AT.plusSeconds(60), AT.plusSeconds(2)));
            assertTrue(store.requestStageCancel(TENANT, stage.id(), "cancel-token", AT.plusSeconds(2)));
            assertTrue(store.finishStage(
                    TENANT,
                    run.id(),
                    stage.id(),
                    0,
                    PipelineStageStatus.CANCELLED,
                    null,
                    null,
                    "CANCELLED_AFTER_SUBMIT",
                    AT.plusSeconds(3)));
            assertTrue(
                    store.finishRun(TENANT, run.id(), 0, PipelineRunStatus.CANCELLED, null, null, AT.plusSeconds(3)));

            PipelineNotificationDelivery sent = new PipelineNotificationDelivery(
                    delivery.id(),
                    TENANT,
                    stage.id(),
                    delivery.channelId(),
                    startedAt,
                    PipelineNotificationStatus.SENT,
                    1,
                    null,
                    AT.plusSeconds(4),
                    "ok",
                    AT,
                    AT.plusSeconds(4));
            assertFalse(store.updateNotification(sent, 0, claimUntil, 0));
            assertTrue(store.updateNotificationAfterCancel(sent, 0, claimUntil, 0));
            assertEquals(
                    PipelineNotificationStatus.SENT,
                    store.notification(TENANT, delivery.id()).orElseThrow().status());
            assertEquals(
                    PipelineRunStatus.CANCELLED,
                    store.findRun(TENANT, run.id()).orElseThrow().status());
        }
    }

    @Test
    void activeRunKeysetPagesDoNotStarveRunsAfterTheFirstTwoHundred(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("active-pages.db"))) {
            PipelineStore store = new JdbcPipelineStore(
                    fixture.jdbc(), DatabaseVendor.SQLITE, new DataSourceTransactionManager(fixture.dataSource()));
            java.util.Set<UUID> expected = new java.util.HashSet<>();
            for (int index = 0; index < 205; index++) {
                PipelineDefinition definition = definition("release-" + index);
                store.createDefinition(definition);
                expected.add(
                        store.createRun(definition, run(definition, 1)).run().id());
            }
            java.util.Set<UUID> seen = new java.util.HashSet<>();
            long cursor = 0;
            UUID cursorId = null;
            while (true) {
                List<PipelineRun> page = store.activeRuns(cursor, cursorId, 200);
                page.forEach(run -> seen.add(run.id()));
                if (page.size() < 200) {
                    break;
                }
                PipelineRun last = page.getLast();
                cursor = last.createdAt().toEpochMilli();
                cursorId = last.id();
            }
            assertEquals(expected, seen);
        }
    }

    private static List<Integer> activeSlots(SqliteFixture fixture) {
        return fixture.jdbc()
                .queryForList(
                        "SELECT active_slot FROM pipeline_run WHERE tenant_id = ? AND active_slot IS NOT NULL"
                                + " ORDER BY active_slot",
                        Integer.class,
                        TENANT.toString());
    }

    private static PipelineRun v2Run(PipelineDefinition definition, long runNo, String concurrencyKey) {
        return v2Run(definition, runNo, concurrencyKey, 5);
    }

    private static PipelineRun v2Run(PipelineDefinition definition, long runNo, String concurrencyKey, int priority) {
        UUID id = UUID.randomUUID();
        PipelineDefinitionSnapshot snapshot = PipelineDefinitionSnapshot.of(definition);
        PipelineRunExecution execution = PipelineRunExecution.v2(
                        concurrencyKey, "{}", PipelineQueueState.WAITING, priority, AT, AT.plusSeconds(3600))
                .withRootRunId(id);
        return new PipelineRun(
                id,
                TENANT,
                definition.id(),
                1,
                PipelineJson.writeSnapshot(snapshot),
                runNo,
                PipelineRunStatus.QUEUED,
                PipelineTriggerSource.MANUAL,
                "owner",
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                0,
                AT,
                AT,
                execution);
    }

    private static PipelineStageRun graphAggregate(PipelineRun run, String key, int maxAttempts) {
        return new PipelineStageRun(
                UUID.randomUUID(),
                TENANT,
                run.id(),
                null,
                key,
                0,
                "",
                null,
                null,
                PipelineStageStatus.QUEUED,
                1,
                "{}",
                "{}",
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                1,
                0,
                0,
                false,
                0,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                AT,
                AT,
                PipelineStageExecution.aggregate(maxAttempts, "deploy-prod"));
    }

    private static PipelineStageRun graphAttempt(PipelineRun run, PipelineStageRun aggregate, int attempt) {
        PipelineStageExecution execution = new PipelineStageExecution(
                "",
                0,
                "{}",
                aggregate.execution().maxAttempts(),
                attempt,
                null,
                null,
                PipelineStageRowRole.ATTEMPT,
                aggregate.id(),
                null,
                null,
                null,
                null,
                "{}",
                "deploy-prod",
                PipelineQueueState.WAITING,
                5,
                AT,
                AT.plusSeconds(3600),
                null,
                null);
        return new PipelineStageRun(
                UUID.randomUUID(),
                TENANT,
                run.id(),
                null,
                aggregate.stageKey(),
                attempt,
                "",
                null,
                null,
                PipelineStageStatus.QUEUED,
                1,
                "{}",
                "{}",
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                1,
                0,
                0,
                false,
                0,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                AT,
                AT,
                execution);
    }

    private static PipelineDefinition v2Definition() {
        UUID id = UUID.randomUUID();
        PipelineStageConfig config = PipelineStageConfig.build(UUID.randomUUID());
        PipelineStageOrchestration orchestration = new PipelineStageOrchestration(
                null,
                com.lightningpom.core.pipeline.PipelineJoin.all(),
                new PipelineRetry(
                        3,
                        PipelineRetry.Backoff.EXPONENTIAL,
                        30,
                        300,
                        List.of(PipelineRetry.On.FAILED, PipelineRetry.On.TIMEOUT),
                        null),
                null,
                null,
                null,
                List.of(),
                null,
                null);
        PipelineStageDefinition stage = new PipelineStageDefinition(
                UUID.randomUUID(),
                TENANT,
                id,
                "build-app",
                PipelineStageKind.BUILD,
                0,
                1,
                config,
                PipelineJson.writeConfig(config),
                PipelineFailurePolicy.STOP_BRANCH,
                PipelineRunIf.ON_SUCCESS,
                60,
                true,
                null,
                AT,
                AT,
                List.of(),
                orchestration);
        PipelineDefinitionOptions options = new PipelineDefinitionOptions(
                2,
                16,
                200,
                PipelineFailurePolicy.STOP_BRANCH,
                7200,
                List.of(new PipelineParameter(
                        "env", PipelineParameter.Type.STRING, true, null, List.of("staging", "prod"), "", false)),
                new PipelineConcurrency("deploy-${params.env}", 2, 8, PipelineConcurrency.OnLimit.QUEUE, 3600, 5));
        return new PipelineDefinition(
                id, TENANT, "v2-release", "", true, 1, 1, "owner", AT, "owner", AT, null, List.of(stage), options);
    }

    @Test
    void definitionFiltersDeletedRowsAndRefuseMissingOrDisabledWrites(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("definition-edges.db"))) {
            PipelineStore store = new JdbcPipelineStore(
                    fixture.jdbc(), DatabaseVendor.SQLITE, new DataSourceTransactionManager(fixture.dataSource()));
            PipelineDefinition definition = definition("filter-me");
            store.createDefinition(definition);
            assertEquals(1, store.definitions(TENANT, "filter", true, 1, 10, 0).size());
            assertEquals(1, store.countDefinitions(TENANT, "filter", true, 1));
            assertEquals(0, store.countDefinitions(TENANT, "filter", false, 1));
            assertThrows(PipelineNameTakenException.class, () -> store.createDefinition(definition));
            assertFalse(store.updateDefinition(definition(UUID.randomUUID(), "missing")));
            assertFalse(store.setDefinitionEnabled(TENANT, UUID.randomUUID(), false, AT));
            assertTrue(store.setDefinitionEnabled(TENANT, definition.id(), false, AT));
            assertThrows(
                    com.lightningpom.pipeline.core.pipeline.PipelineDisabledException.class,
                    () -> store.createRun(definition, run(definition, 1)));
            assertTrue(store.setDefinitionEnabled(TENANT, definition.id(), true, AT));
            assertTrue(store.softDeleteDefinition(TENANT, definition.id(), AT));
            assertTrue(store.findDefinition(TENANT, definition.id()).isEmpty());
            assertTrue(store.findDefinitionIncludingDeleted(TENANT, definition.id())
                    .isPresent());
            assertThrows(PipelineNotFoundException.class, () -> store.createRun(definition, run(definition, 1)));
        }
    }

    @Test
    void runCreationReplaysIdempotencyAndRejectsAnActiveV1Run(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("run-creation-edges.db"))) {
            PipelineStore store = new JdbcPipelineStore(
                    fixture.jdbc(), DatabaseVendor.SQLITE, new DataSourceTransactionManager(fixture.dataSource()));
            PipelineDefinition definition = definition("run-edges");
            store.createDefinition(definition);
            PipelineRun requested = withIdempotency(run(definition, 1), "same");
            PipelineRun first = store.createRun(definition, requested).run();
            PipelineRun replay = store.createRun(definition, requested).run();
            assertEquals(first.id(), replay.id());
            assertThrows(PipelineConflictException.class, () -> store.createRun(definition, run(definition, 2)));
            assertEquals(
                    1,
                    store.runHistory(TENANT, definition.id(), 99L, 10).records().size());
            assertEquals(1, store.runHistory(TENANT, definition.id(), 1L, 10).nextBeforeRunNo());
            assertThrows(
                    PipelineNotFoundException.class,
                    () -> store.createRun(definition(UUID.randomUUID(), "absent"), run(definition, 1)));
        }
    }

    @Test
    void runAndStageLifecycleEdgesRemainFencedAndQueryable(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("lifecycle-edges.db"))) {
            PipelineStore store = new JdbcPipelineStore(
                    fixture.jdbc(), DatabaseVendor.SQLITE, new DataSourceTransactionManager(fixture.dataSource()));
            PipelineDefinition definition = v2Definition();
            store.createDefinition(definition);
            PipelineRun run = store.createRun(definition, v2Run(definition, 1, "lifecycle"))
                    .run();
            assertTrue(store.claimRun(TENANT, run.id(), 0, "instance-a", AT.plusSeconds(90), AT));
            assertTrue(store.pauseRun(TENANT, run.id(), 1, AT));
            assertTrue(store.resumeRun(TENANT, run.id(), 1, AT.plusSeconds(90), AT));
            assertTrue(store.heartbeatRun(TENANT, run.id(), 1, "instance-a", AT.plusSeconds(120), AT));
            assertTrue(store.recoverRun(TENANT, run.id(), 1, "instance-b", AT.plusSeconds(210), AT.plusSeconds(130)));
            assertTrue(store.requestRunTimeout(TENANT, run.id(), AT.plusSeconds(1), AT));
            assertTrue(store.setRunOutputs(TENANT, run.id(), "{\"ok\":true}", AT));
            assertEquals(
                    "build-app",
                    store.stageSnapshot(TENANT, run.id(), "build-app").stageKey());
            assertNull(store.stageSnapshot(TENANT, run.id(), "missing"));
            assertNull(store.stageSnapshot(TENANT, UUID.randomUUID(), "build-app"));
            assertFalse(store.finishRun(TENANT, run.id(), 2, PipelineRunStatus.QUEUED, null, null, AT));
            assertTrue(store.finishRun(TENANT, run.id(), 2, PipelineRunStatus.CANCELLED, null, null, AT));

            PipelineRun stageRun = store.createRun(definition, v2Run(definition, 2, "stage-lifecycle"))
                    .run();
            assertTrue(store.claimRun(TENANT, stageRun.id(), 0, "instance-a", AT.plusSeconds(90), AT));
            long stageToken = store.findRun(TENANT, stageRun.id()).orElseThrow().fencingToken();
            PipelineStageRun aggregate = graphAggregate(stageRun, "build-app", 3);
            PipelineStageRun attempt = graphAttempt(stageRun, aggregate, 1);
            store.createStage(aggregate, stageToken);
            store.createStage(attempt, stageToken);
            assertTrue(store.queueStage(
                    TENANT,
                    attempt.id(),
                    PipelineQueueState.WAITING,
                    AT,
                    AT.plusSeconds(60),
                    "claim",
                    AT.plusSeconds(30),
                    AT));
            assertTrue(store.setStageGraphState(TENANT, aggregate.id(), "TRUE", "ROOT", AT));
            assertTrue(store.setStageOutputs(TENANT, attempt.id(), "{\"digest\":\"a\"}", AT));
            assertTrue(store.startStage(TENANT, attempt.id(), stageToken, AT, AT.plusSeconds(60)));
            assertTrue(store.requestStageTimeout(TENANT, attempt.id(), "timeout-token", AT));
            assertTrue(
                    store.waitStageApproval(TENANT, stageRun.id(), attempt.id(), stageToken, AT.plusSeconds(60), AT));
            assertTrue(store.updateStageAggregate(
                    TENANT,
                    aggregate.id(),
                    PipelineStageStatus.RUNNING,
                    null,
                    null,
                    null,
                    1,
                    null,
                    null,
                    "{\"digest\":\"a\"}",
                    null,
                    AT));
            assertTrue(store.linkStage(
                    TENANT,
                    attempt.id(),
                    stageToken,
                    UUID.randomUUID(),
                    null,
                    null,
                    null,
                    null,
                    UUID.randomUUID(),
                    null,
                    AT));
            assertTrue(store.linkStageSubRun(TENANT, attempt.id(), stageToken, UUID.randomUUID(), AT));
            assertTrue(store.setReleaseBatchIds(TENANT, attempt.id(), stageToken, List.of(UUID.randomUUID()), AT));
            assertEquals(1, store.releaseBatchIds(TENANT, attempt.id()).size());
            assertFalse(store.pauseForApproval(
                    TENANT, stageRun.id(), UUID.randomUUID(), stageToken, AT.plusSeconds(60), AT.plusSeconds(90), AT));
            assertFalse(store.finishStage(
                    TENANT,
                    stageRun.id(),
                    attempt.id(),
                    stageToken,
                    PipelineStageStatus.RUNNING,
                    null,
                    null,
                    null,
                    AT));
            assertTrue(store.finishRun(TENANT, stageRun.id(), stageToken, PipelineRunStatus.CANCELLED, null, null, AT));
        }
    }

    @Test
    void logsArtifactsAndNotificationsRejectStaleLeasesAndKeepMappedLinksIdempotent(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("side-effect-edges.db"))) {
            PipelineStore store = new JdbcPipelineStore(
                    fixture.jdbc(), DatabaseVendor.SQLITE, new DataSourceTransactionManager(fixture.dataSource()));
            PipelineDefinition definition = v2Definition();
            store.createDefinition(definition);
            PipelineRun run = store.createRun(definition, v2Run(definition, 1, "side-effects"))
                    .run();
            assertTrue(store.claimRun(TENANT, run.id(), 0, "instance-a", AT.plusSeconds(90), AT));
            PipelineStageRun aggregate = graphAggregate(run, "build-app", 1);
            PipelineStageRun attempt = graphAttempt(run, aggregate, 1);
            store.createStage(aggregate, 1);
            store.createStage(attempt, 1);
            assertTrue(store.startStage(TENANT, attempt.id(), 1, AT, AT.plusSeconds(60)));
            assertThrows(
                    PipelineConflictException.class,
                    () -> store.appendLog(TENANT, run.id(), attempt.id(), 2, 1, 1, "x\n", 2, AT));
            store.appendLog(TENANT, run.id(), attempt.id(), 1, 1, 1, "one\n", 4, AT);
            assertTrue(store.updateBuildLogCursor(TENANT, attempt.id(), 1, 1, AT));
            assertTrue(store.markLogTruncated(TENANT, attempt.id(), 1, AT));
            assertEquals(1, store.logs(TENANT, attempt.id(), 1, 1, 10).size());
            assertEquals(1, store.collectLogs(AT.plusSeconds(1)));

            PipelineArtifactIndex artifact = artifact(run, attempt, 1);
            assertThrows(PipelineConflictException.class, () -> store.createArtifact(artifact, 2));
            store.createArtifact(artifact, 1);
            assertEquals(
                    1,
                    store.artifactsForStage(TENANT, run.id(), attempt.id(), 1).size());
            assertEquals(
                    1, store.artifactsForStage(TENANT, run.id(), null, null).size());
            store.createMappedArtifact(TENANT, run.id(), attempt.id(), attempt.id(), artifact.id(), AT);
            store.createMappedArtifact(TENANT, run.id(), attempt.id(), attempt.id(), artifact.id(), AT);
            assertEquals(
                    1,
                    fixture.jdbc()
                            .queryForObject(
                                    "SELECT COUNT(*) FROM pipeline_stage_upstream_artifact WHERE tenant_id = ? AND stage_run_id = ?",
                                    Integer.class,
                                    TENANT.toString(),
                                    attempt.id().toString()));
            // The mapped write asserts ownership in the database: a run that does not exist produces no row,
            // and an artifact from a foreign tenant is refused even if the run itself is real.
            store.createMappedArtifact(TENANT, UUID.randomUUID(), attempt.id(), attempt.id(), artifact.id(), AT);
            assertEquals(
                    1,
                    fixture.jdbc()
                            .queryForObject(
                                    "SELECT COUNT(*) FROM pipeline_stage_upstream_artifact WHERE tenant_id = ?",
                                    Integer.class,
                                    TENANT.toString()));
            store.createUpstreamArtifact(
                    new PipelineStageUpstreamArtifact(
                            UUID.randomUUID(), TENANT, run.id(), aggregate.id(), attempt.id(), artifact.id(), AT),
                    1);

            PipelineNotificationDelivery delivery = new PipelineNotificationDelivery(
                    UUID.randomUUID(),
                    TENANT,
                    attempt.id(),
                    UUID.randomUUID(),
                    null,
                    PipelineNotificationStatus.PENDING,
                    0,
                    AT,
                    null,
                    null,
                    AT,
                    AT);
            assertThrows(PipelineConflictException.class, () -> store.createNotification(delivery, 2));
            store.createNotification(delivery, 1);
            assertTrue(store.claimNotification(TENANT, delivery.id(), AT, AT.plusSeconds(30), 1));
            assertFalse(store.dueNotifications(AT.plusSeconds(31), 10).isEmpty());
            assertTrue(store.markNotificationSendStarted(TENANT, delivery.id(), AT.plusSeconds(30), 0, AT, 1));
            assertTrue(store.updateNotification(withStatus(delivery, PipelineNotificationStatus.SENT), 1));
        }
    }

    @Test
    void invalidStoredSnapshotsAndReleaseIdsFailLoudly(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("invalid-json.db"))) {
            PipelineStore store = new JdbcPipelineStore(
                    fixture.jdbc(), DatabaseVendor.SQLITE, new DataSourceTransactionManager(fixture.dataSource()));
            PipelineDefinition definition = v2Definition();
            store.createDefinition(definition);
            PipelineRun run = store.createRun(definition, v2Run(definition, 1, "invalid-json"))
                    .run();
            fixture.jdbc()
                    .update(
                            "UPDATE pipeline_run SET definition_snapshot_json = 'not-json' WHERE tenant_id = ? AND id = ?",
                            TENANT.toString(),
                            run.id().toString());
            assertThrows(IllegalStateException.class, () -> store.stageSnapshot(TENANT, run.id(), "build-app"));
            PipelineStageRun stage = stage(run);
            store.createStage(stage, 0);
            fixture.jdbc()
                    .update(
                            "UPDATE pipeline_stage_run SET release_batch_ids_json = 'not-json' WHERE tenant_id = ? AND id = ?",
                            TENANT.toString(),
                            stage.id().toString());
            assertThrows(IllegalStateException.class, () -> store.releaseBatchIds(TENANT, stage.id()));
        }
    }

    private static PipelineArtifactIndex artifact(PipelineRun run, PipelineStageRun stage, int attempt) {
        return new PipelineArtifactIndex(
                UUID.randomUUID(),
                TENANT,
                run.id(),
                stage.id(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                1,
                UUID.randomUUID(),
                "artifacts/config/1",
                "config/1/manifest.txt",
                "a".repeat(64),
                1,
                9,
                AT.plusSeconds(3600),
                AT,
                attempt);
    }

    private record SeededStage(PipelineStore store, PipelineRun run, PipelineStageRun stage) {}

    private record SeededV2Attempt(
            PipelineStore store, PipelineRun run, PipelineStageRun aggregate, PipelineStageRun first) {}

    private record NotificationSeed(
            PipelineStore store, PipelineStageRun stage, PipelineNotificationDelivery delivery) {}

    private static SeededStage seedRunningStage(SqliteFixture fixture) {
        PipelineStore store = store(fixture);
        PipelineDefinition definition = createDefinition(store, definition());
        PipelineRun run = createRun(store, definition, run(definition, 1));
        store.claimRun(TENANT, run.id(), 0, "instance-a", AT.plusSeconds(90), AT);
        PipelineStageRun stage = stage(run);
        store.createStage(stage, 1);
        store.startStage(TENANT, stage.id(), 1, AT, AT.plusSeconds(60));
        return new SeededStage(store, run, stage);
    }

    private static SeededV2Attempt seedV2Attempt(SqliteFixture fixture) {
        PipelineStore store = store(fixture);
        PipelineDefinition definition = createDefinition(store, v2Definition());
        PipelineRun run = createRun(store, definition, v2Run(definition, 1, "deploy-prod"));
        assertTrue(store.claimRun(TENANT, run.id(), 0, "instance-a", AT.plusSeconds(90), AT));
        PipelineStageRun aggregate = graphAggregate(run, "build-app", 3);
        PipelineStageRun first = graphAttempt(run, aggregate, 1);
        store.createStage(aggregate, 1);
        store.createStage(first, 1);
        assertTrue(store.startStage(TENANT, first.id(), 1, AT, AT.plusSeconds(60)));
        return new SeededV2Attempt(store, run, aggregate, first);
    }

    private static NotificationSeed seedNotification(SqliteFixture fixture) {
        PipelineStore store = store(fixture);
        PipelineDefinition definition = createDefinition(store, definition());
        PipelineRun run = createRun(store, definition, run(definition, 1));
        PipelineStageRun stage = stage(run);
        store.createStage(stage, 0);
        PipelineNotificationDelivery delivery = new PipelineNotificationDelivery(
                UUID.randomUUID(),
                TENANT,
                stage.id(),
                UUID.randomUUID(),
                null,
                PipelineNotificationStatus.PENDING,
                0,
                AT,
                null,
                null,
                AT,
                AT);
        store.createNotification(delivery, 0);
        return new NotificationSeed(store, stage, delivery);
    }

    private static PipelineStore store(SqliteFixture fixture) {
        return new JdbcPipelineStore(
                fixture.jdbc(), DatabaseVendor.SQLITE, new DataSourceTransactionManager(fixture.dataSource()));
    }

    private static PipelineDefinition createDefinition(PipelineStore store, PipelineDefinition definition) {
        store.createDefinition(definition);
        return definition;
    }

    private static PipelineRun createRun(PipelineStore store, PipelineDefinition definition, PipelineRun run) {
        return store.createRun(definition, run).run();
    }

    private static PipelineDefinition definition() {
        return definition("release");
    }

    private static PipelineDefinition definition(String name) {
        return definition(UUID.randomUUID(), name);
    }

    private static PipelineDefinition definition(UUID id, String name) {
        PipelineStageConfig config = PipelineStageConfig.build(UUID.randomUUID());
        PipelineStageDefinition stage = new PipelineStageDefinition(
                UUID.randomUUID(),
                TENANT,
                id,
                "build-app",
                PipelineStageKind.BUILD,
                0,
                1,
                config,
                PipelineJson.writeConfig(config),
                PipelineFailurePolicy.STOP,
                PipelineRunIf.ON_SUCCESS,
                2100,
                true,
                null,
                AT,
                AT);
        return new PipelineDefinition(id, TENANT, name, "", true, 1, 1, "owner", AT, "owner", AT, null, List.of(stage));
    }

    private static PipelineRun run(PipelineDefinition definition, long runNo) {
        PipelineDefinitionSnapshot snapshot = PipelineDefinitionSnapshot.of(definition);
        return new PipelineRun(
                UUID.randomUUID(),
                TENANT,
                definition.id(),
                1,
                PipelineJson.writeSnapshot(snapshot),
                runNo,
                PipelineRunStatus.QUEUED,
                PipelineTriggerSource.MANUAL,
                "owner",
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                AT.plusSeconds(60),
                null,
                0,
                AT,
                AT);
    }

    private static PipelineNotificationDelivery withStatus(
            PipelineNotificationDelivery delivery, PipelineNotificationStatus status) {
        return new PipelineNotificationDelivery(
                delivery.id(),
                delivery.tenantId(),
                delivery.stageRunId(),
                delivery.channelId(),
                delivery.sendStartedAt(),
                status,
                delivery.attempts(),
                delivery.nextAttemptAt(),
                delivery.lastAttemptAt(),
                delivery.lastError(),
                delivery.createdAt(),
                delivery.updatedAt());
    }

    private static PipelineStageRun stage(PipelineRun run) {
        return stage(run, "build-app");
    }

    private static PipelineStageRun stage(PipelineRun run, String stageKey) {
        PipelineStageConfig config = PipelineStageConfig.build(UUID.randomUUID());
        return new PipelineStageRun(
                UUID.randomUUID(),
                TENANT,
                run.id(),
                null,
                stageKey,
                1,
                "",
                PipelineTargetKind.RUNNER,
                null,
                PipelineStageStatus.QUEUED,
                1,
                PipelineJson.writeConfig(config),
                "{}",
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                1,
                0,
                0,
                false,
                0,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                AT,
                AT);
    }
}
