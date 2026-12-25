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
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.pipeline.PipelineDependency;
import com.lightningpom.core.pipeline.PipelineFailurePolicy;
import com.lightningpom.core.pipeline.PipelineStageKind;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineQueueState;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineRunIf;
import com.lightningpom.pipeline.core.pipeline.PipelineStageConfig;
import com.lightningpom.pipeline.core.pipeline.PipelineStageExecution;
import com.lightningpom.pipeline.core.pipeline.PipelineStageOrchestration;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRowRole;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineStageStatus;
import com.lightningpom.pipeline.core.pipeline.PipelineTargetKind;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The cancel decision on its own: given a snapshot and the rows as they are, the planner must say exactly which
 * bucket each stage belongs in. These fixtures build real stage rows (so {@code rowRole} and {@code isTerminal}
 * behave as in production) and mock only the run and the graph scheduler.
 */
class PipelineCancelPlannerTest {

    private static final Instant AT = Instant.parse("2026-11-25T00:00:00Z");
    private static final TenantId TENANT = new TenantId(UUID.randomUUID());
    private static final UUID RUN_ID = UUID.randomUUID();

    private PipelineGraphScheduler graphScheduler;
    private PipelineRun run;
    private PipelineCancelPlanner planner;

    @BeforeEach
    void setUp() {
        graphScheduler = mock(PipelineGraphScheduler.class);
        run = mock(PipelineRun.class);
        when(run.tenantId()).thenReturn(TENANT.value());
        when(run.id()).thenReturn(RUN_ID);
        planner = new PipelineCancelPlanner(graphScheduler, Clock.fixed(AT, ZoneOffset.UTC));
        when(graphScheduler.graphAggregate(any(), any(), any(), any(), any(), any(), any()))
                .thenAnswer(invocation -> aggregate(
                        ((PipelineStageSnapshot) invocation.getArgument(1)).stageKey(), PipelineStageStatus.CANCELLED));
    }

    @Test
    void aStageWithNoRowIsCreatedCancelled() {
        PipelineCancelPlanner.CancelPlan plan = planner.plan(run, snapshot("build"), List.of(), "OPERATOR_CANCEL");

        assertEquals(1, plan.createRows().size());
        assertEquals("build", plan.createRows().getFirst().stageKey());
        assertTrue(plan.aggregateUpdates().isEmpty());
        assertTrue(plan.finishQueuedAttempts().isEmpty());
        assertTrue(plan.cancelRunningAttempts().isEmpty());
    }

    @Test
    void anAggregateWithNoStartedInstanceMovesItselfToCancelled() {
        PipelineStageRun aggregate = aggregate("build", PipelineStageStatus.RUNNING);

        PipelineCancelPlanner.CancelPlan plan = planner.plan(run, snapshot("build"), List.of(aggregate), "CANCEL");

        assertEquals(List.of(), plan.createRows());
        assertEquals(1, plan.aggregateUpdates().size());
        assertEquals(aggregate.id(), plan.aggregateUpdates().getFirst().id());
    }

    @Test
    void aQueuedAttemptIsFinishedLocallyInsteadOfTouched() {
        PipelineStageRun aggregate = aggregate("build", PipelineStageStatus.RUNNING);
        PipelineStageRun queued = attempt(aggregate, PipelineStageStatus.QUEUED, null);

        PipelineCancelPlanner.CancelPlan plan =
                planner.plan(run, snapshot("build"), List.of(aggregate, queued), "CANCEL");

        assertEquals(1, plan.finishQueuedAttempts().size());
        assertEquals(queued.id(), plan.finishQueuedAttempts().getFirst().id());
        assertTrue(plan.aggregateUpdates().isEmpty());
        assertTrue(plan.cancelRunningAttempts().isEmpty());
    }

    @Test
    void aRunningAttemptWithoutATokenIsAskedToStop() {
        PipelineStageRun aggregate = aggregate("build", PipelineStageStatus.RUNNING);
        PipelineStageRun running = attempt(aggregate, PipelineStageStatus.RUNNING, null);

        PipelineCancelPlanner.CancelPlan plan =
                planner.plan(run, snapshot("build"), List.of(aggregate, running), "CANCEL");

        assertEquals(1, plan.cancelRunningAttempts().size());
        assertEquals(running.id(), plan.cancelRunningAttempts().getFirst().id());
        assertTrue(plan.finishQueuedAttempts().isEmpty());
    }

    @Test
    void anAttemptThatAlreadyHoldsATokenOrATerminalAggregateIsLeftAlone() {
        PipelineStageRun aggregate = aggregate("build", PipelineStageStatus.RUNNING);
        PipelineStageRun stopping = attempt(aggregate, PipelineStageStatus.RUNNING, AT.minusSeconds(5));
        PipelineStageRun finishedAggregate = aggregate("notify", PipelineStageStatus.CANCELLED);

        PipelineCancelPlanner.CancelPlan plan = planner.plan(
                run, snapshot("build", "notify"), List.of(aggregate, stopping, finishedAggregate), "CANCEL");

        assertTrue(plan.aggregateUpdates().isEmpty());
        assertTrue(plan.finishQueuedAttempts().isEmpty());
        assertTrue(plan.cancelRunningAttempts().isEmpty());
        assertTrue(plan.createRows().isEmpty());
    }

    @Test
    void anAggregateWithAnInstanceIsNotMovedWhileItsChildrenAre() {
        PipelineStageRun aggregate = aggregate("matrix-build", PipelineStageStatus.RUNNING);
        PipelineStageRun instance = instanceOf(aggregate);

        PipelineCancelPlanner.CancelPlan plan =
                planner.plan(run, snapshot("matrix-build"), List.of(aggregate, instance), "CANCEL");

        // the parent waits for its children; nothing is created for a key that already has rows
        assertTrue(plan.createRows().isEmpty());
        assertTrue(
                plan.aggregateUpdates().stream().noneMatch(row -> row.id().equals(aggregate.id())),
                "a parent with live instances must not be moved to CANCELLED itself");
    }

    private PipelineDefinitionSnapshot snapshot(String... stageKeys) {
        List<PipelineStageSnapshot> stages = java.util.Arrays.stream(stageKeys)
                .map(key -> new PipelineStageSnapshot(
                        key,
                        PipelineStageKind.BUILD,
                        0,
                        1,
                        PipelineStageConfig.build(UUID.randomUUID()),
                        PipelineFailurePolicy.STOP_PIPELINE,
                        PipelineRunIf.ON_SUCCESS,
                        60,
                        true,
                        null,
                        List.<PipelineDependency>of(),
                        PipelineStageOrchestration.empty()))
                .toList();
        return new PipelineDefinitionSnapshot("pipeline", "", true, 2, stages, false);
    }

    private static PipelineStageRun aggregate(String stageKey, PipelineStageStatus status) {
        return PipelineStageRun.aggregate(
                TENANT.value(), RUN_ID, stageKey, status, AT, PipelineStageExecution.aggregate(1, stageKey));
    }

    private static PipelineStageRun instanceOf(PipelineStageRun parent) {
        PipelineStageExecution execution = new PipelineStageExecution(
                "",
                0,
                "{}",
                1,
                1,
                null,
                null,
                PipelineStageRowRole.AGGREGATE,
                null,
                parent.id(),
                null,
                null,
                null,
                "{}",
                null,
                PipelineQueueState.WAITING,
                5,
                null,
                null,
                null,
                null);
        return new PipelineStageRun(
                UUID.randomUUID(),
                TENANT.value(),
                RUN_ID,
                null,
                parent.stageKey(),
                0,
                "",
                null,
                null,
                PipelineStageStatus.RUNNING,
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
                AT,
                null,
                AT,
                AT,
                execution);
    }

    private static PipelineStageRun attempt(
            PipelineStageRun aggregate, PipelineStageStatus status, Instant cancelRequestedAt) {
        PipelineStageExecution execution = new PipelineStageExecution(
                "",
                0,
                "{}",
                1,
                1,
                null,
                null,
                PipelineStageRowRole.ATTEMPT,
                aggregate.id(),
                null,
                null,
                null,
                null,
                "{}",
                null,
                PipelineQueueState.WAITING,
                5,
                null,
                null,
                null,
                null);
        return new PipelineStageRun(
                UUID.randomUUID(),
                TENANT.value(),
                RUN_ID,
                null,
                aggregate.stageKey(),
                1,
                "",
                PipelineTargetKind.RUNNER,
                null,
                status,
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
                cancelRequestedAt,
                null,
                null,
                null,
                status.isTerminal() ? AT : null,
                AT,
                AT,
                AT,
                execution);
    }
}
