package com.lightningpom.infra.jdbc.pipeline;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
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
import com.lightningpom.core.pipeline.PipelineNotFoundException;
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
import com.lightningpom.infra.jdbc.FlywayMigrator;
import com.lightningpom.infra.jdbc.SqliteFixture;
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
            assertEquals(1, store.findStage(TENANT, stage.id()).orElseThrow().artifactCount());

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
                    .target("121")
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
    void cancellationRequiresMatchingTokenAndConfirmedDescendants(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("cancel.db"))) {
            PipelineStore store = new JdbcPipelineStore(
                    fixture.jdbc(), DatabaseVendor.SQLITE, new DataSourceTransactionManager(fixture.dataSource()));
            PipelineDefinition definition = definition();
            store.createDefinition(definition);
            PipelineRun run = store.createRun(definition, run(definition, 1)).run();
            store.claimRun(TENANT, run.id(), 0, "instance-a", AT.plusSeconds(90), AT);
            PipelineStageRun stage = stage(run);
            store.createStage(stage, 1);
            store.startStage(TENANT, stage.id(), 1, AT, AT.plusSeconds(60));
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
            PipelineStore store = new JdbcPipelineStore(
                    fixture.jdbc(), DatabaseVendor.SQLITE, new DataSourceTransactionManager(fixture.dataSource()));
            PipelineDefinition definition = definition();
            store.createDefinition(definition);
            PipelineRun run = store.createRun(definition, run(definition, 1)).run();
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
            PipelineStore store = new JdbcPipelineStore(
                    fixture.jdbc(), DatabaseVendor.SQLITE, new DataSourceTransactionManager(fixture.dataSource()));
            PipelineDefinition definition = definition();
            store.createDefinition(definition);
            PipelineRun run = store.createRun(definition, run(definition, 1)).run();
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
            PipelineRun run = store.createRun(definition, run(definition, 1)).run();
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
            PipelineStore store = new JdbcPipelineStore(
                    fixture.jdbc(), DatabaseVendor.SQLITE, new DataSourceTransactionManager(fixture.dataSource()));
            PipelineDefinition definition = definition();
            store.createDefinition(definition);
            PipelineRun run = store.createRun(definition, run(definition, 1)).run();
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
            PipelineStore store = new JdbcPipelineStore(
                    fixture.jdbc(), DatabaseVendor.SQLITE, new DataSourceTransactionManager(fixture.dataSource()));
            PipelineDefinition definition = definition();
            store.createDefinition(definition);
            PipelineRun run = store.createRun(definition, run(definition, 1)).run();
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

    private static PipelineDefinition definition() {
        return definition("release");
    }

    private static PipelineDefinition definition(String name) {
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
