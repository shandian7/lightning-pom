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
package com.lightningpom.pipeline.controlplane.pipeline;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.pipeline.PipelineFailurePolicy;
import com.lightningpom.core.pipeline.PipelineRunStatus;
import com.lightningpom.core.pipeline.PipelineStageKind;
import com.lightningpom.core.pipeline.PipelineTriggerSource;
import com.lightningpom.pipeline.core.pipeline.PipelineCancelResult;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinition;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineJson;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineRunIf;
import com.lightningpom.pipeline.core.pipeline.PipelineStageConfig;
import com.lightningpom.pipeline.core.pipeline.PipelineStageDefinition;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineStageStatus;
import com.lightningpom.pipeline.core.pipeline.PipelineTargetKind;
import com.lightningpom.pipeline.infra.jdbc.pipeline.JdbcPipelineStore;
import com.lightningpom.platform.infra.jdbc.DatabaseVendor;
import com.lightningpom.platform.infra.jdbc.FlywayMigrator;
import com.lightningpom.platform.infra.jdbc.tx.SpringUnitOfWork;
import com.lightningpom.protocol.StageActivity;
import com.lightningpom.protocol.StageActivityEntry;
import com.lightningpom.protocol.StageActivityKind;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;

/**
 * The reconciler's own verdicts: a cancellation that misses its deadline, a stage that outlives its watchdog,
 * and a machine that reports what it is still running after the platform has written the run off.
 *
 * <p>These rows are what the console reads at 3am, and each path writes a different code for a different
 * reason; a single status assertion would not tell them apart.
 */
class PipelineReconcilerTest {

    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final Instant AT = Instant.parse("2026-11-26T00:00:00Z");
    private static final AgentId AGENT = AgentId.random();

    @TempDir
    Path directory;

    private HikariDataSource dataSource;
    private JdbcPipelineStore store;
    private SpringUnitOfWork unitOfWork;
    private PipelineCancellationDispatcher cancellations;
    private PipelineReconciler reconciler;

    @BeforeEach
    void bootTheSchema() throws Exception {
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl("jdbc:sqlite:" + directory.resolve("reconciler.db"));
        config.setMaximumPoolSize(4);
        dataSource = new HikariDataSource(config);
        new FlywayMigrator(dataSource);
        DataSourceTransactionManager transactions = new DataSourceTransactionManager(dataSource);
        store = new JdbcPipelineStore(new JdbcTemplate(dataSource), DatabaseVendor.SQLITE, transactions);
        unitOfWork = new SpringUnitOfWork(transactions);
        cancellations = mock(PipelineCancellationDispatcher.class);
        reconciler = reconcilerAt(AT, "instance-a");
    }

    private PipelineReconciler reconcilerAt(Instant now, String instanceId) {
        return new PipelineReconciler(
                store,
                mock(com.lightningpom.pipeline.core.pipeline.PipelineApprovalStore.class),
                mock(com.lightningpom.pipeline.core.usecase.DecidePipelineApprovalUseCase.class),
                unitOfWork,
                mock(AuditRecorder.class),
                cancellations,
                new PipelineMetrics(new SimpleMeterRegistry()),
                new StageActivityRegistry(),
                Clock.fixed(now, ZoneOffset.UTC),
                instanceId,
                Duration.ofSeconds(90),
                30,
                Duration.ofSeconds(60),
                15_000);
    }

    @AfterEach
    void closeSchema() {
        dataSource.close();
    }

    @Test
    void aCancellationPastItsDeadlineBecomesAbnormalWithItsOwnCode() {
        PipelineRun run = runningRun();
        store.requestRunCancel(TENANT.value(), run.id(), AT.minusSeconds(1), AT.minusSeconds(60));
        PipelineStageRun stage = stage(run, "build-a", null);
        store.createStage(stage, 1);
        store.startStage(TENANT.value(), stage.id(), 1, AT.minusSeconds(120), AT.plusSeconds(60));

        reconciler.reconcile();

        PipelineRun finished = store.findRun(TENANT.value(), run.id()).orElseThrow();
        assertEquals(PipelineRunStatus.ABNORMAL, finished.status());
        assertEquals("CANCEL_TIMEOUT", finished.errorCode());
        PipelineStageRun stopped = store.findStage(TENANT.value(), stage.id()).orElseThrow();
        assertEquals(PipelineStageStatus.ABNORMAL, stopped.status());
        assertEquals("CANCEL_TIMEOUT", stopped.errorCode());
    }

    @Test
    void aRecoveredRunWaitsForTheExitAckAndThenCancels() {
        PipelineRun run = runningRun();
        PipelineStageRun stage = stage(run, "build-a", null);
        store.createStage(stage, 1);
        store.startStage(TENANT.value(), stage.id(), 1, AT.minusSeconds(60), AT.plusSeconds(600));
        Instant afterLease = AT.plus(Duration.ofMinutes(11));
        doAnswer(invocation -> {
                    PipelineStageRun current =
                            store.findStage(TENANT.value(), stage.id()).orElseThrow();
                    store.acknowledgeStageCancel(
                            TENANT.value(),
                            run.id(),
                            stage.id(),
                            current.attempt(),
                            current.cancelAckToken(),
                            PipelineCancelResult.EXITED,
                            true,
                            false,
                            afterLease);
                    return null;
                })
                .when(cancellations)
                .dispatch(any());

        PipelineReconciler recovering = reconcilerAt(afterLease, "instance-b");
        recovering.reconcile();

        PipelineRun waiting = store.findRun(TENANT.value(), run.id()).orElseThrow();
        assertEquals(PipelineRunStatus.RUNNING, waiting.status());
        assertNotNull(waiting.cancelRequestedAt());
        assertNull(waiting.endedAt());
        PipelineStageRun stopped = store.findStage(TENANT.value(), stage.id()).orElseThrow();
        assertEquals(PipelineStageStatus.CANCELLED, stopped.status());
        assertEquals(PipelineCancelResult.EXITED, stopped.cancelAckResult());

        recovering.reconcile();
        PipelineRun finished = store.findRun(TENANT.value(), run.id()).orElseThrow();
        assertEquals(PipelineRunStatus.CANCELLED, finished.status());
        assertNull(finished.errorCode());
        assertNotNull(finished.endedAt());
    }

    @Test
    void aRecoveredRunWithoutAnAckTimesOut() {
        PipelineRun run = runningRun();
        PipelineStageRun stage = stage(run, "build-a", null);
        store.createStage(stage, 1);
        store.startStage(TENANT.value(), stage.id(), 1, AT.minusSeconds(60), AT.plusSeconds(600));
        Instant afterLease = AT.plus(Duration.ofMinutes(11));

        reconcilerAt(afterLease, "instance-b").reconcile();
        PipelineRun waiting = store.findRun(TENANT.value(), run.id()).orElseThrow();
        assertEquals(PipelineRunStatus.RUNNING, waiting.status());
        assertNotNull(waiting.cancelRequestedAt());
        PipelineStageRun pending = store.findStage(TENANT.value(), stage.id()).orElseThrow();
        assertEquals(PipelineStageStatus.RUNNING, pending.status());
        assertNotNull(pending.cancelRequestedAt());

        reconcilerAt(afterLease.plusSeconds(61), "instance-b").reconcile();
        PipelineRun abnormal = store.findRun(TENANT.value(), run.id()).orElseThrow();
        assertEquals(PipelineRunStatus.ABNORMAL, abnormal.status());
        assertEquals("CANCEL_TIMEOUT", abnormal.errorCode());
        PipelineStageRun timedOut = store.findStage(TENANT.value(), stage.id()).orElseThrow();
        assertEquals(PipelineStageStatus.ABNORMAL, timedOut.status());
        assertEquals("CANCEL_TIMEOUT", timedOut.errorCode());
    }

    @Test
    void aFailureBeforeCancellationSurvivesAnAcknowledgementTimeout() {
        PipelineRun run = runningRun();
        store.requestRunCancel(TENANT.value(), run.id(), AT.minusSeconds(1), AT.minusSeconds(60));
        PipelineStageRun failed = stage(run, "failed", null);
        store.createStage(failed, 1);
        assertTrue(store.finishStage(
                TENANT.value(),
                run.id(),
                failed.id(),
                1,
                PipelineStageStatus.FAILED,
                "ORIGINAL_FAILURE",
                null,
                null,
                AT.minusSeconds(30)));
        PipelineStageRun active = stage(run, "active", null);
        store.createStage(active, 1);
        assertTrue(store.startStage(TENANT.value(), active.id(), 1, AT.minusSeconds(20), AT.plusSeconds(60)));

        reconciler.reconcile();

        PipelineRun finished = store.findRun(TENANT.value(), run.id()).orElseThrow();
        assertEquals(PipelineRunStatus.FAILED, finished.status());
        assertEquals("ORIGINAL_FAILURE", finished.errorCode());
    }

    @Test
    void aStagePastItsWatchdogIsAbnormalAndNotCancelled() {
        PipelineRun run = runningRun();
        PipelineStageRun stage = stage(run, "build-a", null);
        store.createStage(stage, 1);
        store.startStage(TENANT.value(), stage.id(), 1, AT.minusSeconds(120), AT.minusSeconds(1));
        doAnswer(invocation -> {
                    PipelineStageRun current =
                            store.findStage(TENANT.value(), stage.id()).orElseThrow();
                    store.recordLateCancelAck(
                            TENANT.value(),
                            run.id(),
                            stage.id(),
                            1,
                            current.cancelAckToken(),
                            PipelineCancelResult.EXITED,
                            AT);
                    return null;
                })
                .when(cancellations)
                .dispatch(any());

        reconciler.reconcile();

        PipelineStageRun watched = store.findStage(TENANT.value(), stage.id()).orElseThrow();
        assertEquals(PipelineStageStatus.ABNORMAL, watched.status());
        assertEquals("TIMEOUT", watched.errorCode());
        assertEquals(PipelineCancelResult.EXITED, watched.cancelAckResult());
        // The timeout verdict is written before dispatch, so even an immediate late ACK cannot turn it into CANCELLED.
        assertEquals(
                PipelineRunStatus.RUNNING,
                store.findRun(TENANT.value(), run.id()).orElseThrow().status());
    }

    @Test
    void aReportedStageOfATerminalRunIsStoppedAndAnEmptyReportIsAnIdleAnswer() {
        PipelineRun run = runningRun();
        PipelineStageRun stage = stage(run, "build-a", UUID.randomUUID());
        store.createStage(stage, 1);
        store.startStage(TENANT.value(), stage.id(), 1, AT, AT.plusSeconds(600));
        store.finishRun(TENANT.value(), run.id(), 1, PipelineRunStatus.ABNORMAL, "STALE_LEASE", null, AT);
        when(cancellations.stopReported(any(), any())).thenReturn("late-1");

        var ack = reconciler.reconcileActivity(
                agent(),
                new StageActivity(
                        "activity-1",
                        List.of(StageActivityEntry.of(
                                StageActivityKind.BUILD, stage.buildRunId().toString()))));
        assertEquals(1, ack.reported());
        assertEquals(1, ack.confirmed());
        assertEquals(List.of(stage.id().toString()), ack.stopRequested());
        assertTrue(!ack.idle());

        var idle = reconciler.reconcileActivity(agent(), new StageActivity("activity-2", List.of()));
        assertEquals(0, idle.confirmed());
        assertTrue(idle.idle(), "an empty report is the acknowledgement that the machine has nothing running");
    }

    @Test
    void aReconnectingAgentGetsTheFramesItsRunsAreStillWaitingFor() {
        PipelineRun run = runningRun();
        store.requestRunCancel(TENANT.value(), run.id(), AT.plusSeconds(60), AT);
        PipelineStageRun stage = stage(run, "build-a", UUID.randomUUID());
        store.createStage(stage, 1);
        store.startStage(TENANT.value(), stage.id(), 1, AT, AT.plusSeconds(600));
        store.requestStageCancel(TENANT.value(), stage.id(), "token-1", AT);

        reconciler.reconcileAgent(agent());

        verify(cancellations, times(1)).dispatch(any());
    }

    private PipelineRun runningRun() {
        PipelineDefinition definition = definition();
        store.createDefinition(definition);
        PipelineRun queued = store.createRun(
                        definition,
                        new PipelineRun(
                                UUID.randomUUID(),
                                TENANT.value(),
                                definition.id(),
                                1,
                                PipelineJson.writeSnapshot(new PipelineDefinitionSnapshot(
                                        "reconcile", "", true, 1, List.of(buildSnapshot()), false)),
                                1,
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
                                AT))
                .run();
        store.claimRun(TENANT.value(), queued.id(), 0, "instance-a", AT.plus(Duration.ofMinutes(10)), AT);
        return store.findRun(TENANT.value(), queued.id()).orElseThrow();
    }

    private PipelineStageRun stage(PipelineRun run, String key, UUID buildRunId) {
        return new PipelineStageRun(
                UUID.randomUUID(),
                TENANT.value(),
                run.id(),
                null,
                key,
                1,
                "",
                PipelineTargetKind.RUNNER,
                AGENT.value(),
                PipelineStageStatus.QUEUED,
                1,
                PipelineJson.writeConfig(PipelineStageConfig.build(UUID.randomUUID())),
                "{}",
                null,
                buildRunId,
                null,
                null,
                null,
                null,
                AGENT.value(),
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

    private static PipelineDefinition definition() {
        UUID id = UUID.randomUUID();
        PipelineStageSnapshot snapshot = buildSnapshot();
        PipelineStageDefinition row = new PipelineStageDefinition(
                UUID.randomUUID(),
                TENANT.value(),
                id,
                snapshot.stageKey(),
                snapshot.kind(),
                snapshot.positionIndex(),
                snapshot.configVersion(),
                snapshot.config(),
                PipelineJson.writeConfig(snapshot.config()),
                snapshot.failurePolicy(),
                snapshot.runIf(),
                snapshot.timeoutSeconds(),
                true,
                null,
                AT,
                AT);
        return new PipelineDefinition(
                id, TENANT.value(), "reconcile", "", true, 1, 1, "owner", AT, "owner", AT, null, List.of(row));
    }

    private static PipelineStageSnapshot buildSnapshot() {
        return new PipelineStageSnapshot(
                "build-a",
                PipelineStageKind.BUILD,
                0,
                1,
                PipelineStageConfig.build(UUID.randomUUID()),
                PipelineFailurePolicy.STOP,
                PipelineRunIf.ON_SUCCESS,
                600,
                true,
                null);
    }

    private static AgentRecord agent() {
        return new AgentRecord(AGENT, TENANT, "runner-1", "302a0607", "1.0.0", AT, AT, null);
    }
}
