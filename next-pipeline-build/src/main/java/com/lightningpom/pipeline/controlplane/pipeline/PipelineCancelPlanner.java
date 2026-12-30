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

import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRowRole;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineStageStatus;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;

/**
 * Decides what a graph cancellation has to touch, without writing anything.
 *
 * <p>Split out of {@link PipelineExecutor}'s cancel path so the question "which rows does a cancel move, and how"
 * is answered in one place. The executor still owns applying the moves (creating rows, finishing a queued stage,
 * handing a stop token to the dispatcher) because those go through its collaborators; the planner returns the
 * four buckets and holds no callback, which is what keeps the cancel path from reaching back into the driver.
 *
 * <p>The three moves mirror the rules the executor spelled out: a stage with no row gets a {@code CANCELLED}
 * row so the timeline accounts for it; a row that never started is finished here (the dispatcher only reaches
 * RUNNING work); a RUNNING row without a token gets one so the dispatcher can reach it.
 */
final class PipelineCancelPlanner {

    private final PipelineGraphScheduler graphScheduler;
    private final Clock clock;

    PipelineCancelPlanner(PipelineGraphScheduler graphScheduler, Clock clock) {
        this.graphScheduler = graphScheduler;
        this.clock = clock;
    }

    /** The bucketed moves for one cancel pass; {@code reason} is already resolved for the run. */
    CancelPlan plan(PipelineRun run, PipelineDefinitionSnapshot snapshot, List<PipelineStageRun> rows, String reason) {
        List<PipelineStageRun> createRows = createRows(run, snapshot, rows, reason);
        AttemptMoves moves = attemptMoves(rows);
        return new CancelPlan(
                createRows, moves.aggregateUpdates(), moves.finishQueuedAttempts(), moves.cancelRunningAttempts());
    }

    private List<PipelineStageRun> createRows(
            PipelineRun run, PipelineDefinitionSnapshot snapshot, List<PipelineStageRun> rows, String reason) {
        List<PipelineStageRun> createRows = new ArrayList<>();
        for (PipelineStageSnapshot definition : snapshot.stages()) {
            if (rows.stream()
                    .noneMatch(stage -> stage.rowRole() == PipelineStageRowRole.AGGREGATE
                            && stage.stageKey().equals(definition.stageKey()))) {
                createRows.add(graphScheduler.graphAggregate(
                        run, definition, PipelineStageStatus.CANCELLED, null, null, reason, clock.instant()));
            }
        }
        return createRows;
    }

    private static AttemptMoves attemptMoves(List<PipelineStageRun> rows) {
        List<PipelineStageRun> aggregateUpdates = new ArrayList<>();
        List<PipelineStageRun> finishQueuedAttempts = new ArrayList<>();
        List<PipelineStageRun> cancelRunningAttempts = new ArrayList<>();
        for (PipelineStageRun aggregate : rows) {
            if (aggregate.rowRole() != PipelineStageRowRole.AGGREGATE || aggregate.isTerminal()) {
                continue;
            }
            if (hasInstance(rows, aggregate)) {
                continue;
            }
            PipelineStageRun attempt = attemptOf(rows, aggregate);
            if (attempt == null) {
                aggregateUpdates.add(aggregate);
            } else if (queued(attempt)) {
                finishQueuedAttempts.add(attempt);
            } else if (runningWithoutCancel(attempt)) {
                cancelRunningAttempts.add(attempt);
            }
        }
        return new AttemptMoves(aggregateUpdates, finishQueuedAttempts, cancelRunningAttempts);
    }

    private static boolean hasInstance(List<PipelineStageRun> rows, PipelineStageRun aggregate) {
        return rows.stream()
                .anyMatch(stage -> stage.rowRole() == PipelineStageRowRole.AGGREGATE
                        && aggregate.id().equals(stage.execution().parentStageRunId()));
    }

    private static PipelineStageRun attemptOf(List<PipelineStageRun> rows, PipelineStageRun aggregate) {
        return rows.stream()
                .filter(stage -> stage.rowRole() == PipelineStageRowRole.ATTEMPT
                        && aggregate.id().equals(stage.aggregateStageRunId())
                        && stage.currentAttempt() == aggregate.currentAttempt())
                .findFirst()
                .orElse(null);
    }

    private static boolean queued(PipelineStageRun attempt) {
        return attempt.status() == PipelineStageStatus.QUEUED
                || attempt.status() == PipelineStageStatus.WAITING_APPROVAL;
    }

    private static boolean runningWithoutCancel(PipelineStageRun attempt) {
        return attempt.status() == PipelineStageStatus.RUNNING && attempt.cancelRequestedAt() == null;
    }

    /** Buckets of work: rows to create, aggregate rows to move, attempts to finish, attempts to stop. */
    record CancelPlan(
            List<PipelineStageRun> createRows,
            List<PipelineStageRun> aggregateUpdates,
            List<PipelineStageRun> finishQueuedAttempts,
            List<PipelineStageRun> cancelRunningAttempts) {}

    private record AttemptMoves(
            List<PipelineStageRun> aggregateUpdates,
            List<PipelineStageRun> finishQueuedAttempts,
            List<PipelineStageRun> cancelRunningAttempts) {}
}
