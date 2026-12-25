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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.pipeline.PipelineRunStatus;
import com.lightningpom.core.pipeline.PipelineTriggerSource;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageConfig;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageStatus;
import com.lightningpom.pipeline.core.pipeline.PipelineStore;
import com.lightningpom.pipeline.core.pipeline.PipelineTargetKind;
import com.lightningpom.protocol.StageActivity;
import com.lightningpom.protocol.StageActivityAck;
import com.lightningpom.protocol.StageActivityEntry;
import com.lightningpom.protocol.StageActivityKind;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/**
 * The control plane's half of the activity report: resolve what a runner says it is running, and stop only the
 * work the platform has already written off.
 *
 * <p>The two mistakes worth pinning are opposite. Acting on a run that is still active would put a second
 * actor into a cancellation the executor owns; ignoring a terminal run is the bug the whole frame exists for,
 * because nobody else would ever ask that machine to stop. The empty report is the third case: it must be
 * acknowledged as idle without inventing work.
 */
class PipelineActivityReconciliationTest {

    private static final Instant AT = Instant.parse("2026-11-26T00:00:00Z");
    /** The unit of work the test stands in: an in-process call with nothing to commit around it. */
    private static final UnitOfWork UNIT_OF_WORK = new UnitOfWork() {
        @Override
        public <T> T run(Supplier<T> work) {
            return work.get();
        }
    };

    private static final TenantId TENANT = new TenantId(UUID.randomUUID());
    private static final AgentRecord AGENT =
            new AgentRecord(AgentId.random(), TENANT, "runner-1", "00", "1.0.0", AT, AT, null);

    private final PipelineStore store = mock(PipelineStore.class);
    private final AuditRecorder audit = mock(AuditRecorder.class);
    private final PipelineCancellationDispatcher cancellations = mock(PipelineCancellationDispatcher.class);
    private final PipelineMetrics metrics = mock(PipelineMetrics.class);

    @Test
    void anEmptyReportIsAcknowledgedAsIdle() {
        StageActivityAck ack = reconciler().reconcileActivity(AGENT, new StageActivity("a-1", List.of()));

        assertTrue(ack.idle());
        assertEquals(0, ack.reported());
        assertEquals(0, ack.confirmed());
        assertTrue(ack.stopRequested().isEmpty());
        verify(audit, never()).append(any());
    }

    @Test
    void aStageOfATerminalRunIsStoppedAndAudited() {
        PipelineStageRun stage = stage(PipelineStageStatus.RUNNING, UUID.randomUUID());
        PipelineRun run = run(PipelineRunStatus.ABNORMAL);
        when(store.findStageByBuildRun(TENANT.value(), UUID.fromString(BUILD_ID)))
                .thenReturn(Optional.of(stage));
        when(store.findRun(TENANT.value(), stage.runId())).thenReturn(Optional.of(run));
        when(cancellations.stopReported(run, stage)).thenReturn("late-token");

        StageActivityAck ack = reconciler().reconcileActivity(AGENT, report(BUILD_ID));

        assertEquals(1, ack.confirmed());
        assertEquals(List.of(stage.id().toString()), ack.stopRequested());
        assertFalse(ack.idle());
        ArgumentCaptor<AuditEvent> event = ArgumentCaptor.forClass(AuditEvent.class);
        verify(audit).append(event.capture());
        assertTrue(
                event.getValue().detail().contains("STAGE_REPORTED_RUNNING"),
                "the recovery stop is recorded as a cancel with the reason that produced it");
        assertEquals("agent:" + AGENT.id(), event.getValue().actor());
    }

    @Test
    void anActiveRunIsLeftToItsOwnExecutor() {
        PipelineStageRun stage = stage(PipelineStageStatus.RUNNING, UUID.randomUUID());
        when(store.findStageByBuildRun(TENANT.value(), UUID.fromString(BUILD_ID)))
                .thenReturn(Optional.of(stage));
        when(store.findRun(TENANT.value(), stage.runId())).thenReturn(Optional.of(run(PipelineRunStatus.RUNNING)));

        StageActivityAck ack = reconciler().reconcileActivity(AGENT, report(BUILD_ID));

        assertEquals(1, ack.confirmed());
        assertTrue(ack.stopRequested().isEmpty());
        verify(cancellations, never()).stopReported(any(), any());
        verify(audit, never()).append(any());
    }

    @Test
    void anUnknownTargetIsCountedAsUnconfirmedAndNothingIsStopped() {
        when(store.findStageByBuildRun(TENANT.value(), UUID.fromString(BUILD_ID)))
                .thenReturn(Optional.empty());

        StageActivityAck ack = reconciler().reconcileActivity(AGENT, report(BUILD_ID));

        assertEquals(1, ack.reported());
        assertEquals(0, ack.confirmed());
        verify(cancellations, never()).stopReported(any(), any());
    }

    @Test
    void aReportTheStoreCannotResolveIsStillAnswered() {
        // A command id is a free string; a lookup that finds nothing must not become a 500 on the socket.
        when(store.findStageByCommandId(TENANT.value(), "cmd-1")).thenReturn(Optional.empty());

        StageActivityAck ack = reconciler()
                .reconcileActivity(
                        AGENT,
                        new StageActivity("a-2", List.of(StageActivityEntry.of(StageActivityKind.SCRIPT, "cmd-1"))));

        assertEquals(0, ack.confirmed());
        assertFalse(ack.idle());
    }

    @Test
    void twoMissingHeartbeatReportsAreAuditedOnceAndRecoveryRearmsTheWindow() {
        StageActivityRegistry registry = new StageActivityRegistry();
        registry.record(AGENT, AT);

        reconciler(Clock.fixed(AT.plusSeconds(29), ZoneOffset.UTC), registry).reconcile();
        verify(audit, never()).append(any());

        PipelineReconciler atDeadline = reconciler(Clock.fixed(AT.plusSeconds(30), ZoneOffset.UTC), registry);
        atDeadline.reconcile();
        atDeadline.reconcile();
        ArgumentCaptor<AuditEvent> event = ArgumentCaptor.forClass(AuditEvent.class);
        verify(audit).append(event.capture());
        assertEquals(PipelineReconciler.AGENT_UNREPORTED, event.getValue().action());
        assertEquals("agent/" + AGENT.id(), event.getValue().target());
        assertTrue(event.getValue().detail().contains("outcome=UNREPORTED"));
        assertTrue(event.getValue().detail().contains("count=2"));

        registry.record(AGENT, AT.plusSeconds(31));
        reconciler(Clock.fixed(AT.plusSeconds(61), ZoneOffset.UTC), registry).reconcile();
        verify(audit, times(2)).append(any());
    }

    private static final String BUILD_ID = "11111111-2222-4333-8444-555555555555";

    private static StageActivity report(String buildRunId) {
        return new StageActivity("a-1", List.of(StageActivityEntry.of(StageActivityKind.BUILD, buildRunId)));
    }

    private PipelineReconciler reconciler() {
        return reconciler(Clock.fixed(AT, ZoneOffset.UTC), new StageActivityRegistry());
    }

    private PipelineReconciler reconciler(Clock clock, StageActivityRegistry registry) {
        return new PipelineReconciler(
                store,
                mock(com.lightningpom.pipeline.core.pipeline.PipelineApprovalStore.class),
                mock(com.lightningpom.pipeline.core.usecase.DecidePipelineApprovalUseCase.class),
                UNIT_OF_WORK,
                audit,
                cancellations,
                metrics,
                registry,
                clock,
                "instance-a",
                Duration.ofSeconds(90),
                30,
                Duration.ofSeconds(60),
                15_000);
    }

    private static PipelineRun run(PipelineRunStatus status) {
        boolean terminal = status.isTerminal();
        return new PipelineRun(
                UUID.randomUUID(),
                TENANT.value(),
                UUID.randomUUID(),
                1,
                "{\"stages\":[]}",
                1,
                status,
                PipelineTriggerSource.MANUAL,
                "owner",
                null,
                null,
                null,
                null,
                AT,
                terminal ? AT : null,
                terminal ? "STALE_LEASE" : null,
                null,
                null,
                null,
                null,
                1,
                AT,
                AT);
    }

    private static PipelineStageRun stage(PipelineStageStatus status, UUID buildRunId) {
        PipelineStageConfig config = PipelineStageConfig.build(UUID.randomUUID());
        return new PipelineStageRun(
                UUID.randomUUID(),
                TENANT.value(),
                UUID.randomUUID(),
                null,
                "build-app",
                1,
                "build",
                PipelineTargetKind.RUNNER,
                null,
                status,
                1,
                "{}",
                "{}",
                null,
                buildRunId,
                null,
                null,
                null,
                null,
                UUID.randomUUID(),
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
    }
}
