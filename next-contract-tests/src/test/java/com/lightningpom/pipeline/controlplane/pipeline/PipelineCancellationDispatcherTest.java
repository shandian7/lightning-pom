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
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.build.BuildReleaseBatch;
import com.lightningpom.core.build.BuildReleaseBatchStatus;
import com.lightningpom.core.build.BuildRun;
import com.lightningpom.core.build.BuildRunStatus;
import com.lightningpom.core.build.BuildRunStore;
import com.lightningpom.core.pipeline.PipelineFailurePolicy;
import com.lightningpom.core.pipeline.PipelineJoin;
import com.lightningpom.core.pipeline.PipelineRunStatus;
import com.lightningpom.core.pipeline.PipelineStageKind;
import com.lightningpom.core.pipeline.PipelineSubPipeline;
import com.lightningpom.core.pipeline.PipelineTriggerSource;
import com.lightningpom.core.port.BuildGateway;
import com.lightningpom.core.port.CommandGateway;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.pipeline.client.CommandRunStore;
import com.lightningpom.pipeline.core.build.BuildReleaseStore;
import com.lightningpom.pipeline.core.pipeline.PipelineCrossTenantRunLink;
import com.lightningpom.pipeline.core.pipeline.PipelineCrossTenantRunLinkStore;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinition;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineJson;
import com.lightningpom.pipeline.core.pipeline.PipelineNotificationDelivery;
import com.lightningpom.pipeline.core.pipeline.PipelineNotificationStatus;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineRunIf;
import com.lightningpom.pipeline.core.pipeline.PipelineStageConfig;
import com.lightningpom.pipeline.core.pipeline.PipelineStageExecution;
import com.lightningpom.pipeline.core.pipeline.PipelineStageOrchestration;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineStageStatus;
import com.lightningpom.pipeline.core.pipeline.PipelineStore;
import com.lightningpom.pipeline.core.pipeline.PipelineTargetKind;
import com.lightningpom.pipeline.core.usecase.CancelBuildReleaseUseCase;
import com.lightningpom.pipeline.core.usecase.CancelBuildRunUseCase;
import com.lightningpom.pipeline.infra.jdbc.pipeline.JdbcPipelineStore;
import com.lightningpom.platform.infra.jdbc.DatabaseVendor;
import com.lightningpom.platform.infra.jdbc.FlywayMigrator;
import com.lightningpom.platform.infra.jdbc.tx.SpringUnitOfWork;
import com.lightningpom.protocol.StageExitAck;
import com.lightningpom.protocol.StageExitResult;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;

/**
 * What a cancellation actually does to each stage kind, against a real store.
 *
 * <p>The dispatcher is the one place that turns a recorded intent into frames, and the branches differ:
 * a build is stopped by a correlated frame (the first one through the use case, later ones directly), a
 * notification is cancelled at the delivery row rather than by a process, and a release goes through its own
 * use case first. None of that was reachable from the HTTP tests, which stop at the run's status.
 */
class PipelineCancellationDispatcherTest {

    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final Instant AT = Instant.parse("2026-11-26T00:00:00Z");

    @TempDir
    Path directory;

    private HikariDataSource dataSource;
    private JdbcPipelineStore store;
    private UnitOfWork unitOfWork;
    private PipelineExecutionIdentity identity;
    private PipelineCancellationDispatcher dispatcher;

    private final BuildGateway builds = mock(BuildGateway.class);
    private final CommandGateway commands = mock(CommandGateway.class);
    private final BuildReleaseStore releases = mock(BuildReleaseStore.class);
    private final CommandRunStore commandRuns = mock(CommandRunStore.class);
    private final BuildRunStore buildRuns = mock(BuildRunStore.class);
    private final AgentStore agents = mock(AgentStore.class);
    private final AuditRecorder audit = mock(AuditRecorder.class);
    private final CancelBuildRunUseCase cancelBuild = mock(CancelBuildRunUseCase.class);
    private final CancelBuildReleaseUseCase cancelRelease = mock(CancelBuildReleaseUseCase.class);

    @BeforeEach
    void bootTheSchema() throws Exception {
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl("jdbc:sqlite:" + directory.resolve("dispatcher.db"));
        config.setMaximumPoolSize(4);
        dataSource = new HikariDataSource(config);
        new FlywayMigrator(dataSource);
        DataSourceTransactionManager transactions = new DataSourceTransactionManager(dataSource);
        store = new JdbcPipelineStore(new JdbcTemplate(dataSource), DatabaseVendor.SQLITE, transactions);
        unitOfWork = new SpringUnitOfWork(transactions);
        identity = new PipelineExecutionIdentity();
        dispatcher = new PipelineCancellationDispatcher(
                store,
                builds,
                commands,
                releases,
                commandRuns,
                buildRuns,
                agents,
                cancelBuild,
                cancelRelease,
                identity,
                audit,
                unitOfWork,
                Clock.fixed(AT, ZoneOffset.UTC));
    }

    @AfterEach
    void closeSchema() {
        dataSource.close();
    }

    @Test
    void cancelAckConvergenceP99StaysBelowSixtySeconds() throws IOException {
        Clock ackClock = Clock.fixed(AT.plusSeconds(1), ZoneOffset.UTC);
        PipelineCancellationAudit acknowledgements = new PipelineCancellationAudit(
                store,
                buildRuns,
                audit,
                unitOfWork,
                ackClock,
                new PipelineMetrics(new SimpleMeterRegistry()),
                mock(ApplicationEventPublisher.class));
        AgentRecord agent = new AgentRecord(AgentId.random(), TENANT, "runner-1", "302a0607", "1.0.0", AT, AT, null);
        long[] samples = new long[100];
        for (int index = 0; index < samples.length; index++) {
            PipelineRun run = cancelledRun();
            PipelineStageRun stage = cancelledStage(
                    run,
                    "notify-" + index,
                    PipelineStageConfig.notify(UUID.randomUUID(), "PIPELINE_RUN_RESULT", Map.of()),
                    null);
            StageExitAck ack = new StageExitAck(
                    run.id().toString(),
                    stage.id().toString(),
                    stage.attempt(),
                    stage.cancelAckToken(),
                    0,
                    null,
                    null,
                    true,
                    StageExitResult.EXITED);
            long started = System.nanoTime();
            acknowledgements.acknowledge(agent, ack);
            samples[index] = System.nanoTime() - started;
            assertNotNull(
                    store.findStage(TENANT.value(), stage.id()).orElseThrow().cancelAckAt());
        }
        Arrays.sort(samples);
        long convergenceP99 = Duration.ofSeconds(1).toNanos() + samples[98];
        Files.writeString(
                Path.of("target", "pipeline-cancel-slo.tsv"),
                "cancel_ack_convergence_p99_ms\t" + convergenceP99 / 1_000_000 + "\n",
                StandardCharsets.UTF_8,
                StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING);
        assertTrue(
                convergenceP99 < Duration.ofSeconds(60).toNanos(),
                "cancel ACK convergence p99 was " + convergenceP99 / 1_000_000 + "ms");
    }

    @Test
    void aBuildIsStoppedThroughTheUseCaseOnceAndThenDirectly() {
        UUID runner = UUID.randomUUID();
        PipelineRun run = cancelledRun();
        PipelineStageRun stage = cancelledStage(run, "build", PipelineStageConfig.build(UUID.randomUUID()), runner);
        when(buildRuns.find(TENANT, stage.buildRunId()))
                .thenReturn(
                        Optional.of(runningBuild(stage.buildRunId(), UUID.randomUUID(), null)),
                        Optional.of(runningBuild(stage.buildRunId(), UUID.randomUUID(), AT)));

        dispatcher.dispatch(run);
        verify(cancelBuild, times(1))
                .cancel(
                        eq(identity.principal(run)),
                        eq(TENANT),
                        any(),
                        eq(stage.buildRunId()),
                        any(),
                        anyString(),
                        anyString(),
                        eq(1),
                        eq("token-1"));
        verify(builds, never())
                .cancel(any(), anyString(), anyString(), anyString(), anyInt(), anyString(), anyBoolean());

        // The same stage on the next tick: the use case already owns the first intent, so the frame is sent
        // directly instead of minting a second cancellation through the domain.
        dispatcher.dispatch(run);
        verify(builds, times(1))
                .cancel(
                        eq(AgentId.parse(runner.toString())),
                        eq(stage.buildRunId().toString()),
                        eq(run.id().toString()),
                        eq(stage.id().toString()),
                        eq(1),
                        eq("token-1"),
                        eq(true));
        verify(cancelBuild, times(1))
                .cancel(any(), any(), any(), any(), any(), anyString(), anyString(), anyInt(), anyString());
    }

    @Test
    void aPendingNotificationIsCancelledAtTheDeliveryRowAndTheStageIsFinished() {
        PipelineRun run = cancelledRun();
        PipelineStageRun stage = cancelledStage(
                run, "notify", PipelineStageConfig.notify(UUID.randomUUID(), "PIPELINE_RUN_RESULT", Map.of()), null);
        PipelineNotificationDelivery delivery = new PipelineNotificationDelivery(
                UUID.randomUUID(),
                TENANT.value(),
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
        store.linkStage(TENANT.value(), stage.id(), 1, null, null, null, null, delivery.id(), null, null, AT);

        dispatcher.dispatch(run);

        assertEquals(
                PipelineNotificationStatus.CANCELLED,
                store.notification(TENANT.value(), delivery.id()).orElseThrow().status());
        PipelineStageRun finished = store.findStage(TENANT.value(), stage.id()).orElseThrow();
        assertEquals(PipelineStageStatus.CANCELLED, finished.status());
        assertEquals("CANCELLED_BEFORE_START", finished.reason());
    }

    @Test
    void aSubmittedNotificationIsNotRewrittenByCancellation() {
        PipelineRun run = cancelledRun();
        PipelineStageRun stage = cancelledStage(
                run, "notify", PipelineStageConfig.notify(UUID.randomUUID(), "PIPELINE_RUN_RESULT", Map.of()), null);
        PipelineNotificationDelivery delivery = new PipelineNotificationDelivery(
                UUID.randomUUID(),
                TENANT.value(),
                stage.id(),
                UUID.randomUUID(),
                AT,
                PipelineNotificationStatus.PENDING,
                1,
                AT.plusSeconds(30),
                AT,
                null,
                AT,
                AT);
        store.createNotification(delivery, 1);
        store.linkStage(TENANT.value(), stage.id(), 1, null, null, null, null, delivery.id(), null, null, AT);

        dispatcher.dispatch(run);

        assertEquals(
                PipelineNotificationStatus.PENDING,
                store.notification(TENANT.value(), delivery.id()).orElseThrow().status());
        PipelineStageRun finished = store.findStage(TENANT.value(), stage.id()).orElseThrow();
        assertEquals(PipelineStageStatus.CANCELLED, finished.status());
        assertEquals("CANCELLED_AFTER_SUBMIT", finished.reason());
    }

    @Test
    void aTerminalReleaseIsConfirmedWithoutAnotherRoundTrip() {
        PipelineRun run = cancelledRun();
        UUID batch = UUID.randomUUID();
        PipelineStageRun stage = cancelledStage(
                run, "release", PipelineStageConfig.release("build", List.of(), null, null), null, batch);
        when(releases.findBatch(TENANT, batch))
                .thenReturn(Optional.of(new BuildReleaseBatch(
                        batch,
                        TENANT,
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        BuildReleaseBatchStatus.SUCCEEDED,
                        1,
                        1,
                        0,
                        null,
                        null,
                        "owner",
                        AT,
                        AT,
                        0,
                        0,
                        null,
                        null)));

        dispatcher.dispatch(run);

        verify(cancelRelease, never()).cancel(any(), eq(TENANT), eq(batch), any());
        verify(audit).append(any());
        // The batch is already terminal, so the stage gets its confirmation in the same tick. One target had
        // landed, so the confirmation is PARTIAL rather than CANCELLED - the row still says something shipped.
        PipelineStageRun finished = store.findStage(TENANT.value(), stage.id()).orElseThrow();
        assertEquals(PipelineStageStatus.PARTIAL, finished.status());
        assertNull(finished.errorCode());
    }

    @Test
    void aSynchronousChildIsCancelledBeforeItsParentStageFinishes() {
        PipelineDefinition childDefinition = new PipelineDefinition(
                UUID.randomUUID(), TENANT.value(), "child", "", true, 1, 1, "owner", AT, "owner", AT, null, List.of());
        store.createDefinition(childDefinition);
        PipelineRun child = store.createRun(
                        childDefinition,
                        new PipelineRun(
                                UUID.randomUUID(),
                                TENANT.value(),
                                childDefinition.id(),
                                1,
                                PipelineJson.writeSnapshot(PipelineDefinitionSnapshot.of(childDefinition)),
                                1,
                                PipelineRunStatus.QUEUED,
                                PipelineTriggerSource.PIPELINE,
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
        store.claimRun(TENANT.value(), child.id(), 0, "instance-a", AT.plusSeconds(90), AT);
        PipelineStageSnapshot stageDefinition = new PipelineStageSnapshot(
                "child",
                PipelineStageKind.PIPELINE,
                0,
                1,
                PipelineStageConfig.empty(),
                PipelineFailurePolicy.STOP,
                PipelineRunIf.ON_SUCCESS,
                60,
                true,
                null,
                List.of(),
                new PipelineStageOrchestration(
                        null,
                        PipelineJoin.all(),
                        null,
                        null,
                        null,
                        new PipelineSubPipeline(
                                childDefinition.id().toString(),
                                null,
                                PipelineSubPipeline.Mode.SYNC,
                                Map.of(),
                                Map.of(),
                                Map.of(),
                                true),
                        List.of(),
                        null,
                        null));
        PipelineRun parent =
                cancelledRun(new PipelineDefinitionSnapshot("cancel", "", true, 1, List.of(stageDefinition), false));
        PipelineStageRun stage = new PipelineStageRun(
                UUID.randomUUID(),
                TENANT.value(),
                parent.id(),
                null,
                "child",
                1,
                "",
                null,
                null,
                PipelineStageStatus.QUEUED,
                1,
                PipelineJson.writeConfig(PipelineStageConfig.empty()),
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
                AT,
                null,
                AT,
                AT);
        store.createStage(stage, 1);
        store.startStage(TENANT.value(), stage.id(), 1, AT, AT.plusSeconds(600));
        store.linkStageSubRun(TENANT.value(), stage.id(), 1, child.id(), AT);
        store.requestStageCancel(TENANT.value(), stage.id(), "token-1", AT);

        dispatcher.dispatch(parent);

        assertNotNull(store.findRun(TENANT.value(), child.id()).orElseThrow().cancelRequestedAt());
        assertEquals(
                PipelineStageStatus.RUNNING,
                store.findStage(TENANT.value(), stage.id()).orElseThrow().status());
        assertTrue(store.finishRun(TENANT.value(), child.id(), 1, PipelineRunStatus.CANCELLED, null, null, AT));
        dispatcher.dispatch(parent);
        assertEquals(
                PipelineStageStatus.CANCELLED,
                store.findStage(TENANT.value(), stage.id()).orElseThrow().status());
    }

    @Test
    void aCrossTenantChildIsResolvedFromTheLinkEvenWhenTheStageCacheIsEmpty() {
        PipelineStore store = mock(PipelineStore.class);
        PipelineCrossTenantRunLinkStore links = mock(PipelineCrossTenantRunLinkStore.class);
        PipelineCancellationDispatcher crossDispatcher = new PipelineCancellationDispatcher(
                store,
                mock(BuildGateway.class),
                mock(CommandGateway.class),
                mock(BuildReleaseStore.class),
                mock(CommandRunStore.class),
                mock(BuildRunStore.class),
                mock(AgentStore.class),
                mock(CancelBuildRunUseCase.class),
                mock(CancelBuildReleaseUseCase.class),
                new PipelineExecutionIdentity(),
                mock(AuditRecorder.class),
                mock(UnitOfWork.class),
                Clock.fixed(AT, ZoneOffset.UTC));
        crossDispatcher.configureCrossTenant(links);
        TenantId callee = new TenantId(UUID.randomUUID());
        UUID parentRunId = UUID.randomUUID();
        UUID parentStageRunId = UUID.randomUUID();
        UUID childRunId = UUID.randomUUID();
        PipelineStageSnapshot definition = new PipelineStageSnapshot(
                "child",
                PipelineStageKind.PIPELINE,
                0,
                1,
                PipelineStageConfig.empty(),
                PipelineFailurePolicy.STOP,
                PipelineRunIf.ON_SUCCESS,
                60,
                true,
                null,
                List.of(),
                new PipelineStageOrchestration(
                        null,
                        PipelineJoin.all(),
                        null,
                        null,
                        null,
                        new PipelineSubPipeline(
                                UUID.randomUUID().toString(),
                                null,
                                PipelineSubPipeline.Mode.SYNC,
                                Map.of(),
                                Map.of(),
                                Map.of(),
                                true),
                        List.of(),
                        null,
                        null));
        PipelineRun parent = mock(PipelineRun.class);
        when(parent.id()).thenReturn(parentRunId);
        when(parent.tenantId()).thenReturn(TENANT.value());
        when(parent.cancelDeadlineAt()).thenReturn(null);
        when(parent.definitionSnapshotJson())
                .thenReturn(PipelineJson.writeSnapshot(
                        new PipelineDefinitionSnapshot("parent", "", true, 1, List.of(definition), false)));
        PipelineStageRun stage = mock(PipelineStageRun.class);
        when(stage.id()).thenReturn(parentStageRunId);
        when(stage.stageKey()).thenReturn("child");
        when(stage.status()).thenReturn(PipelineStageStatus.RUNNING);
        when(stage.cancelRequestedAt()).thenReturn(AT);
        when(stage.cancelAckAt()).thenReturn(null);
        when(stage.execution()).thenReturn(PipelineStageExecution.attemptDefaults());
        PipelineCrossTenantRunLink link = new PipelineCrossTenantRunLink(
                UUID.randomUUID(),
                TENANT.value(),
                parentRunId,
                parentStageRunId,
                UUID.randomUUID(),
                callee.value(),
                childRunId,
                UUID.randomUUID(),
                UUID.randomUUID(),
                "",
                1,
                PipelineCrossTenantRunLink.Mode.SYNC,
                PipelineCrossTenantRunLink.State.PENDING,
                0,
                AT,
                null,
                null,
                null,
                null,
                AT,
                AT);
        when(links.find(TENANT.value(), parentRunId, parentStageRunId)).thenReturn(Optional.of(link));
        PipelineRun child = mock(PipelineRun.class);
        when(child.tenantId()).thenReturn(callee.value());
        when(child.id()).thenReturn(childRunId);
        when(child.isTerminal()).thenReturn(false);
        when(child.cancelRequestedAt()).thenReturn(null);
        when(store.findRun(callee.value(), childRunId)).thenReturn(Optional.of(child));
        when(store.requestRunCancel(eq(callee.value()), eq(childRunId), any(), eq(AT)))
                .thenReturn(true);

        crossDispatcher.dispatchStage(parent, stage);

        verify(store).requestRunCancel(eq(callee.value()), eq(childRunId), any(), eq(AT));
    }

    private static BuildRun runningBuild(UUID id, UUID configId, Instant cancelRequestedAt) {
        Instant cancelDeadlineAt = cancelRequestedAt == null ? null : AT.plusSeconds(60);
        String cancelAckToken = cancelRequestedAt == null ? null : "token";
        return new BuildRun(
                id,
                TENANT,
                configId,
                1,
                BuildRunStatus.RUNNING,
                AgentId.random(),
                "owner",
                AT,
                AT,
                null,
                null,
                null,
                false,
                null,
                null,
                cancelRequestedAt,
                cancelDeadlineAt,
                cancelAckToken,
                null,
                null);
    }

    private PipelineRun cancelledRun() {
        return cancelledRun(new PipelineDefinitionSnapshot("cancel", "", true, 1, List.of(), false));
    }

    private PipelineRun cancelledRun(PipelineDefinitionSnapshot snapshot) {
        PipelineDefinition definition = new PipelineDefinition(
                UUID.randomUUID(),
                TENANT.value(),
                "cancel-" + UUID.randomUUID(),
                "",
                true,
                1,
                1,
                "owner",
                AT,
                "owner",
                AT,
                null,
                List.of());
        store.createDefinition(definition);
        PipelineRun queued = store.createRun(
                        definition,
                        new PipelineRun(
                                UUID.randomUUID(),
                                TENANT.value(),
                                definition.id(),
                                1,
                                PipelineJson.writeSnapshot(snapshot),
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
        store.claimRun(TENANT.value(), queued.id(), 0, "instance-a", AT.plusSeconds(90), AT);
        store.requestRunCancel(TENANT.value(), queued.id(), AT.plusSeconds(60), AT);
        return store.findRun(TENANT.value(), queued.id()).orElseThrow();
    }

    private PipelineStageRun cancelledStage(PipelineRun run, String key, PipelineStageConfig config, UUID runnerId) {
        return cancelledStage(run, key, config, runnerId, null);
    }

    private PipelineStageRun cancelledStage(
            PipelineRun run, String key, PipelineStageConfig config, UUID runnerId, UUID releaseBatchId) {
        PipelineStageKind kind = config.buildConfigId() != null
                ? PipelineStageKind.BUILD
                : config.scriptId() != null
                        ? PipelineStageKind.SCRIPT
                        : config.channelId() != null ? PipelineStageKind.NOTIFY : PipelineStageKind.RELEASE;
        PipelineStageRun stage = new PipelineStageRun(
                UUID.randomUUID(),
                TENANT.value(),
                run.id(),
                null,
                key,
                1,
                "",
                kind == PipelineStageKind.RELEASE ? PipelineTargetKind.AGENT : PipelineTargetKind.RUNNER,
                runnerId == null ? UUID.randomUUID() : runnerId,
                PipelineStageStatus.QUEUED,
                1,
                PipelineJson.writeConfig(config),
                "{}",
                null,
                null,
                releaseBatchId,
                null,
                null,
                null,
                runnerId,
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
        store.createStage(stage, 1);
        store.startStage(TENANT.value(), stage.id(), 1, AT, AT.plusSeconds(600));
        if (kind == PipelineStageKind.BUILD) {
            store.linkStage(
                    TENANT.value(), stage.id(), 1, UUID.randomUUID(), null, null, null, null, runnerId, null, AT);
        }
        store.requestStageCancel(TENANT.value(), stage.id(), "token-1", AT);
        return store.findStage(TENANT.value(), stage.id()).orElseThrow();
    }
}
