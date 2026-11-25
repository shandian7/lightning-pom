package com.lightningpom.infra.jdbc.pipeline;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.pipeline.PipelineArtifactIndex;
import com.lightningpom.core.pipeline.PipelineCancelResult;
import com.lightningpom.core.pipeline.PipelineConflictException;
import com.lightningpom.core.pipeline.PipelineDefinition;
import com.lightningpom.core.pipeline.PipelineDefinitionSnapshot;
import com.lightningpom.core.pipeline.PipelineFailurePolicy;
import com.lightningpom.core.pipeline.PipelineJson;
import com.lightningpom.core.pipeline.PipelineNameTakenException;
import com.lightningpom.core.pipeline.PipelineNotificationDelivery;
import com.lightningpom.core.pipeline.PipelineNotificationStatus;
import com.lightningpom.core.pipeline.PipelineRun;
import com.lightningpom.core.pipeline.PipelineRunIf;
import com.lightningpom.core.pipeline.PipelineRunStatus;
import com.lightningpom.core.pipeline.PipelineStageConfig;
import com.lightningpom.core.pipeline.PipelineStageDefinition;
import com.lightningpom.core.pipeline.PipelineStageKind;
import com.lightningpom.core.pipeline.PipelineStageRun;
import com.lightningpom.core.pipeline.PipelineStageStatus;
import com.lightningpom.core.pipeline.PipelineStore;
import com.lightningpom.core.pipeline.PipelineTargetKind;
import com.lightningpom.core.pipeline.PipelineTriggerSource;
import com.lightningpom.infra.jdbc.DatabaseVendor;
import com.lightningpom.infra.jdbc.SqliteFixture;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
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

            PipelineRun run = store.createRun(definition, run(definition, store.reserveRunNo(TENANT, definition.id())));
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
            assertEquals(1, store.logs(TENANT, stage.id(), 1, 10).size());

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

            assertTrue(store.finishStage(
                    TENANT, run.id(), stage.id(), 1, PipelineStageStatus.SUCCEEDED, null, null, null, AT));
            assertTrue(store.finishRun(TENANT, run.id(), 1, PipelineRunStatus.SUCCEEDED, null, null, AT));
            assertTrue(store.activeRun(TENANT, definition.id()).isEmpty());
        }
    }

    @Test
    void activeSlotAndIdempotencyAreDatabaseConstraints(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("conflict.db"))) {
            PipelineStore store = new JdbcPipelineStore(
                    fixture.jdbc(), DatabaseVendor.SQLITE, new DataSourceTransactionManager(fixture.dataSource()));
            PipelineDefinition definition = definition();
            store.createDefinition(definition);
            PipelineRun first =
                    store.createRun(definition, run(definition, store.reserveRunNo(TENANT, definition.id())));
            long conflictingRunNo = store.reserveRunNo(TENANT, definition.id());
            TransactionTemplate transactions =
                    new TransactionTemplate(new DataSourceTransactionManager(fixture.dataSource()));
            assertThrows(
                    PipelineConflictException.class,
                    () -> transactions.executeWithoutResult(
                            status -> store.createRun(definition, run(definition, conflictingRunNo))));
            assertEquals(
                    first.id(),
                    store.activeRun(TENANT, definition.id()).orElseThrow().id());
            assertTrue(store.finishRun(TENANT, first.id(), 0, PipelineRunStatus.CANCELLED, null, null, AT));
            PipelineRun second =
                    store.createRun(definition, run(definition, store.reserveRunNo(TENANT, definition.id())));
            assertEquals(3, second.runNo(), "a failed insert never reuses its reserved run number");
        }
    }

    @Test
    void cancellationRequiresMatchingTokenAndConfirmedDescendants(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("cancel.db"))) {
            PipelineStore store = new JdbcPipelineStore(
                    fixture.jdbc(), DatabaseVendor.SQLITE, new DataSourceTransactionManager(fixture.dataSource()));
            PipelineDefinition definition = definition();
            store.createDefinition(definition);
            PipelineRun run = store.createRun(definition, run(definition, store.reserveRunNo(TENANT, definition.id())));
            store.claimRun(TENANT, run.id(), 0, "instance-a", AT.plusSeconds(90), AT);
            PipelineStageRun stage = stage(run);
            store.createStage(stage, 1);
            store.startStage(TENANT, stage.id(), 1, AT, AT.plusSeconds(60));
            assertTrue(store.requestStageCancel(TENANT, stage.id(), "token", AT));
            assertFalse(store.acknowledgeStageCancel(
                    TENANT, run.id(), stage.id(), 1, "wrong", PipelineCancelResult.EXITED, true, false, AT));
            assertTrue(store.acknowledgeStageCancel(
                    TENANT, run.id(), stage.id(), 1, "token", PipelineCancelResult.EXITED, false, false, AT));
            assertEquals(
                    PipelineStageStatus.ABNORMAL,
                    store.findStage(TENANT, stage.id()).orElseThrow().status());
        }
    }

    @Test
    void aReportedBuildResolvesItsStageAndALateAckNeverRewritesTheVerdict(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("activity.db"))) {
            PipelineStore store = new JdbcPipelineStore(
                    fixture.jdbc(), DatabaseVendor.SQLITE, new DataSourceTransactionManager(fixture.dataSource()));
            PipelineDefinition definition = definition();
            store.createDefinition(definition);
            PipelineRun run = store.createRun(definition, run(definition, store.reserveRunNo(TENANT, definition.id())));
            store.claimRun(TENANT, run.id(), 0, "instance-a", AT.plusSeconds(90), AT);
            PipelineStageRun stage = stage(run);
            store.createStage(stage, 1);
            store.startStage(TENANT, stage.id(), 1, AT, AT.plusSeconds(60));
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

            assertEquals(1, store.definitions(TENANT, "rele", true, 10, 0).size());
            assertEquals(1, store.countDefinitions(TENANT, "rele", true));
            assertEquals(0, store.countDefinitions(TENANT, "nothing-matches", null));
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
            assertTrue(store.softDeleteDefinition(TENANT, definition.id(), AT.plusSeconds(12)));
            assertTrue(store.findDefinition(TENANT, definition.id()).isEmpty());
            assertTrue(store.findDefinitionIncludingDeleted(TENANT, definition.id())
                    .isPresent());

            PipelineRun first =
                    store.createRun(definition, run(definition, store.reserveRunNo(TENANT, definition.id())));
            assertTrue(store.claimRun(TENANT, first.id(), 0, "instance-a", AT.plusSeconds(90), AT));
            assertTrue(store.heartbeatRun(TENANT, first.id(), 1, "instance-a", AT.plusSeconds(120), AT.plusSeconds(5)));
            assertEquals(1, store.activeRuns(AT.plusSeconds(5)).size());
            assertTrue(
                    store.finishRun(TENANT, first.id(), 1, PipelineRunStatus.SUCCEEDED, null, null, AT.plusSeconds(6)));

            PipelineRun second = store.createRun(
                    definition, withIdempotency(run(definition, store.reserveRunNo(TENANT, definition.id())), "key-1"));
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
            PipelineStore store = new JdbcPipelineStore(
                    fixture.jdbc(), DatabaseVendor.SQLITE, new DataSourceTransactionManager(fixture.dataSource()));
            PipelineDefinition definition = definition();
            store.createDefinition(definition);
            PipelineRun run = store.createRun(definition, run(definition, store.reserveRunNo(TENANT, definition.id())));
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
            PipelineStore store = new JdbcPipelineStore(
                    fixture.jdbc(), DatabaseVendor.SQLITE, new DataSourceTransactionManager(fixture.dataSource()));
            PipelineDefinition definition = definition();
            store.createDefinition(definition);
            PipelineRun run = store.createRun(definition, run(definition, store.reserveRunNo(TENANT, definition.id())));
            PipelineStageRun stage = stage(run);
            store.createStage(stage, 0);
            PipelineNotificationDelivery delivery = new PipelineNotificationDelivery(
                    UUID.randomUUID(),
                    TENANT,
                    stage.id(),
                    UUID.randomUUID(),
                    PipelineNotificationStatus.PENDING,
                    0,
                    AT,
                    null,
                    null,
                    AT,
                    AT);
            store.createNotification(delivery, 0);
            PipelineNotificationDelivery dead = new PipelineNotificationDelivery(
                    delivery.id(),
                    TENANT,
                    stage.id(),
                    delivery.channelId(),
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
            PipelineStore store = new JdbcPipelineStore(
                    fixture.jdbc(), DatabaseVendor.SQLITE, new DataSourceTransactionManager(fixture.dataSource()));
            PipelineDefinition definition = definition();
            store.createDefinition(definition);
            PipelineRun run = store.createRun(definition, run(definition, store.reserveRunNo(TENANT, definition.id())));
            PipelineStageRun stage = stage(run);
            store.createStage(stage, 0);
            PipelineNotificationDelivery delivery = new PipelineNotificationDelivery(
                    UUID.randomUUID(),
                    TENANT,
                    stage.id(),
                    UUID.randomUUID(),
                    PipelineNotificationStatus.PENDING,
                    0,
                    AT,
                    null,
                    null,
                    AT,
                    AT);
            store.createNotification(delivery, 0);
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

    private static PipelineDefinition definition() {
        PipelineStageConfig config = PipelineStageConfig.build(UUID.randomUUID());
        UUID id = UUID.randomUUID();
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
        return new PipelineDefinition(
                id, TENANT, "release", "", true, 1, 1, "owner", AT, "owner", AT, null, List.of(stage));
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
