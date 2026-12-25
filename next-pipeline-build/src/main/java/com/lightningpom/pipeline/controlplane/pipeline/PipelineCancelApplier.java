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

import com.lightningpom.core.pipeline.PipelineRunStatus;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRowRole;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineStageStatus;
import com.lightningpom.pipeline.core.pipeline.PipelineState;
import com.lightningpom.pipeline.core.pipeline.PipelineStore;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Applies a {@link PipelineCancelPlanner.CancelPlan} and finishes the run when nothing is left to move.
 *
 * <p>The planner decides what a cancel touches; this class performs it - create the missing rows, move the
 * aggregates, finish the queued attempts through the finisher, stop the running ones, hand the cancellation to
 * the dispatcher, roll up the instance graph, and settle the run if every row is terminal. Pulled out of
 * {@link PipelineExecutor} so the cancel path reads as "plan, then apply" end to end.
 */
final class PipelineCancelApplier {

    private final PipelineStore store;
    private final UnitOfWork unitOfWork;
    private final Clock clock;
    private final PipelineGraphInstanceManager graphInstances;
    private final PipelineCancellationDispatcher cancellations;
    private final PipelineStageFinisher finisher;
    private final PipelineRunFinalizer finalizer;

    PipelineCancelApplier(
            PipelineStore store,
            UnitOfWork unitOfWork,
            Clock clock,
            PipelineGraphInstanceManager graphInstances,
            PipelineCancellationDispatcher cancellations,
            PipelineStageFinisher finisher,
            PipelineRunFinalizer finalizer) {
        this.store = store;
        this.unitOfWork = unitOfWork;
        this.clock = clock;
        this.graphInstances = graphInstances;
        this.cancellations = cancellations;
        this.finisher = finisher;
        this.finalizer = finalizer;
    }

    void apply(
            PipelineRun run,
            PipelineDefinitionSnapshot snapshot,
            List<PipelineStageRun> rows,
            PipelineCancelPlanner.CancelPlan plan,
            String reason,
            String code,
            String message) {
        List<PipelineStageRun> working = new ArrayList<>(rows);
        for (PipelineStageRun cancelled : plan.createRows()) {
            unitOfWork.run(() -> store.createStage(cancelled, run.fencingToken()));
            working.add(cancelled);
        }
        Instant now = clock.instant();
        for (PipelineStageRun aggregate : plan.aggregateUpdates()) {
            store.updateStageAggregate(
                    run.tenantId(),
                    aggregate.id(),
                    PipelineStageStatus.CANCELLED,
                    null,
                    null,
                    reason,
                    aggregate.currentAttempt(),
                    null,
                    aggregate.execution().lastFailureCode(),
                    aggregate.execution().outputsJson(),
                    now,
                    now);
        }
        for (PipelineStageRun attempt : plan.finishQueuedAttempts()) {
            finisher.finishStage(
                    run,
                    definition(snapshot, attempt.stageKey()),
                    attempt,
                    PipelineStageStatus.CANCELLED,
                    null,
                    null,
                    reason);
        }
        for (PipelineStageRun attempt : plan.cancelRunningAttempts()) {
            store.requestStageCancel(
                    run.tenantId(), attempt.id(), UUID.randomUUID().toString(), clock.instant());
        }
        cancellations.dispatch(store.findRun(run.tenantId(), run.id()).orElse(run));
        List<PipelineStageRun> after = store.stages(run.tenantId(), run.id());
        graphInstances.rollupCancelledGraphInstances(run, snapshot, after);
        after = store.stages(run.tenantId(), run.id());
        if (after.stream().allMatch(PipelineStageRun::isTerminal)) {
            List<PipelineStageRun> aggregates = after.stream()
                    .filter(stage -> stage.rowRole() == PipelineStageRowRole.AGGREGATE
                            && stage.execution().parentStageRunId() == null)
                    .toList();
            PipelineRunStatus status = PipelineState.summarize(aggregates, true);
            String finalCode = status == PipelineRunStatus.FAILED
                    ? aggregates.stream()
                            .map(PipelineStageRun::errorCode)
                            .filter(Objects::nonNull)
                            .findFirst()
                            .orElse(code)
                    : code;
            finalizer.finish(run, status, finalCode, message);
        }
    }

    private static PipelineStageSnapshot definition(PipelineDefinitionSnapshot snapshot, String stageKey) {
        return snapshot.stages().stream()
                .filter(item -> item.stageKey().equals(stageKey))
                .findFirst()
                .orElse(null);
    }
}
