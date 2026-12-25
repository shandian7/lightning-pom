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
import com.lightningpom.pipeline.core.pipeline.PipelineStageRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineStageStatus;
import com.lightningpom.pipeline.core.pipeline.PipelineState;
import com.lightningpom.pipeline.core.pipeline.PipelineStore;
import com.lightningpom.pipeline.core.pipeline.PipelineTargetKind;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * The cancel-convergence half of an executor tick: turns a cancel request into a terminal run without waiting
 * for the deadline that would call it {@code ABNORMAL}. Extracted from {@code PipelineExecutor} so the graph
 * and linear cancel paths live next to the planner and applier they drive.
 *
 * <p>Behaviour is unchanged, including the rule that only a run with every row terminal gets its verdict, and
 * that an unconfirmable descendant keeps the verdict {@code ABNORMAL}.
 */
final class RunCancelConverger {

    private final PipelineStore store;
    private final UnitOfWork unitOfWork;
    private final Clock clock;
    private final PipelineStageRows rows;
    private final PipelineStageFinisher finisher;
    private final PipelineRunFinalizer finalizer;
    private final PipelineCancelPlanner cancelPlanner;
    private final PipelineCancelApplier cancelApplier;
    private final PipelineCancellationDispatcher cancellations;
    private final PipelineScriptFanoutDriver scriptFanouts;

    RunCancelConverger(
            PipelineStore store,
            UnitOfWork unitOfWork,
            Clock clock,
            PipelineStageRows rows,
            PipelineStageFinisher finisher,
            PipelineRunFinalizer finalizer,
            PipelineCancelPlanner cancelPlanner,
            PipelineCancelApplier cancelApplier,
            PipelineCancellationDispatcher cancellations,
            PipelineScriptFanoutDriver scriptFanouts) {
        this.store = store;
        this.unitOfWork = unitOfWork;
        this.clock = clock;
        this.rows = rows;
        this.finisher = finisher;
        this.finalizer = finalizer;
        this.cancelPlanner = cancelPlanner;
        this.cancelApplier = cancelApplier;
        this.cancellations = cancellations;
        this.scriptFanouts = scriptFanouts;
    }

    void converge(PipelineRun run) {
        if (run.execution().definitionFormatVersion() == 2) {
            convergeGraph(run);
            return;
        }
        PipelineDefinitionSnapshot snapshot;
        try {
            snapshot = PipelinePayloads.definitionSnapshot(run);
        } catch (RuntimeException _) {
            finishRun(run, PipelineRunStatus.ABNORMAL, "SNAPSHOT_INVALID", "definition snapshot cannot be read");
            return;
        }
        List<PipelineStageRun> stages = new ArrayList<>(store.stages(run.tenantId(), run.id()));
        markMissingStagesCancelled(run, snapshot, stages);
        requestCancelForActiveStages(run, stages);
        finishCompletedFanoutParents(run, snapshot, stages);
        cancellations.dispatch(store.findRun(run.tenantId(), run.id()).orElse(run));
        List<PipelineStageRun> after = store.stages(run.tenantId(), run.id());
        if (after.stream().allMatch(PipelineStageRun::isTerminal)) {
            finishRun(run, PipelineState.summarize(after, true), null, null);
        }
    }

    void convergeGraph(PipelineRun run) {
        convergeGraph(run, null, null, "CANCELLED_BEFORE_START");
    }

    /**
     * Brings a cancelled graph run to a verdict without waiting for a deadline that would call it
     * {@code ABNORMAL}.
     *
     * <p>Three kinds of stage can be in the way, and each has its own move. A stage the executor never created
     * gets a {@code CANCELLED} row so the timeline accounts for every configured stage. A stage created but not
     * started has no process to stop and is finished here - the dispatcher only speaks to RUNNING work, so
     * leaving it would stall the run forever. A RUNNING stage without a stop token appeared after the cancel
     * transaction read the rows (the executor started it in the same tick), and is given a token here so the
     * dispatcher can reach it on the dispatch below.
     *
     * <p>Only when every row is terminal does the run get its verdict, and that verdict is {@code ABNORMAL}
     * whenever a descendant could not be confirmed - the same rule as everywhere else.
     */
    void convergeGraph(PipelineRun run, String code, String message, String cancelReason) {
        PipelineDefinitionSnapshot snapshot;
        try {
            snapshot = PipelinePayloads.definitionSnapshot(run);
        } catch (RuntimeException _) {
            finishRun(run, PipelineRunStatus.ABNORMAL, "SNAPSHOT_INVALID", "definition snapshot cannot be read");
            return;
        }
        List<PipelineStageRun> rows = new ArrayList<>(store.stages(run.tenantId(), run.id()));
        boolean runTimedOut = "RUN_TIMEOUT".equals(run.errorCode())
                || rows.stream().anyMatch(stage -> "CANCELLED_BY_RUN_TIMEOUT".equals(stage.reason()));
        String resolvedReason = runTimedOut ? "CANCELLED_BY_RUN_TIMEOUT" : cancelReason;
        String resolvedCode = runTimedOut ? "RUN_TIMEOUT" : code;
        String resolvedMessage = runTimedOut ? "pipeline run deadline elapsed" : message;
        PipelineCancelPlanner.CancelPlan plan = cancelPlanner.plan(run, snapshot, rows, resolvedReason);
        cancelApplier.apply(run, snapshot, rows, plan, resolvedReason, resolvedCode, resolvedMessage);
    }

    /** Gives every configured stage the cancel path never created a CANCELLED row so the timeline is complete. */
    private void markMissingStagesCancelled(
            PipelineRun run, PipelineDefinitionSnapshot snapshot, List<PipelineStageRun> stages) {
        for (PipelineStageSnapshot definition : snapshot.stages()) {
            if (stages.stream().noneMatch(stage -> stage.stageKey().equals(definition.stageKey()))) {
                PipelineStageRun cancelled = rows.stage(run, definition, "{}", null, null);
                unitOfWork.run(() -> {
                    store.createStage(cancelled, run.fencingToken());
                    store.finishStage(
                            run.tenantId(),
                            run.id(),
                            cancelled.id(),
                            run.fencingToken(),
                            PipelineStageStatus.CANCELLED,
                            null,
                            null,
                            "CANCELLED_BEFORE_START",
                            clock.instant());
                });
                stages.add(cancelled);
            }
        }
    }

    /** Finishes stages that have no process to stop and gives a token to RUNNING work that needs one. */
    private void requestCancelForActiveStages(PipelineRun run, List<PipelineStageRun> stages) {
        for (PipelineStageRun stage : stages) {
            if (stage.isTerminal()) {
                continue;
            }
            if (stage.status() == PipelineStageStatus.QUEUED
                    || stage.status() == PipelineStageStatus.WAITING_APPROVAL) {
                unitOfWork.run(() -> store.finishStage(
                        run.tenantId(),
                        run.id(),
                        stage.id(),
                        run.fencingToken(),
                        PipelineStageStatus.CANCELLED,
                        null,
                        null,
                        "CANCELLED_BEFORE_START",
                        clock.instant()));
            } else if (stage.status() == PipelineStageStatus.RUNNING
                    && stage.cancelRequestedAt() == null
                    && (stage.buildRunId() != null
                            || stage.commandRunId() != null
                            || stage.releaseBatchId() != null
                            || stage.targetKind() == PipelineTargetKind.RUNNER
                            || stage.targetKind() == PipelineTargetKind.CHANNEL)) {
                unitOfWork.run(() -> store.requestStageCancel(
                        run.tenantId(), stage.id(), UUID.randomUUID().toString(), clock.instant()));
            }
        }
    }

    /** Closes aggregate parent rows once every fan-out child is terminal. */
    private void finishCompletedFanoutParents(
            PipelineRun run, PipelineDefinitionSnapshot snapshot, List<PipelineStageRun> stages) {
        for (PipelineStageRun parent : stages) {
            if (parent.status() != PipelineStageStatus.RUNNING
                    || !parent.targetKey().isEmpty()) {
                continue;
            }
            List<PipelineStageRun> children = stages.stream()
                    .filter(stage -> stage.stageKey().equals(parent.stageKey())
                            && !stage.targetKey().isEmpty())
                    .toList();
            if (children.isEmpty() || !children.stream().allMatch(PipelineStageRun::isTerminal)) {
                continue;
            }
            PipelineStageSnapshot definition = snapshot.stages().stream()
                    .filter(stage -> stage.stageKey().equals(parent.stageKey()))
                    .findFirst()
                    .orElse(null);
            if (definition != null) {
                finisher.finishStage(
                        run,
                        definition,
                        parent,
                        scriptFanouts.fanoutStatus(children),
                        scriptFanouts.fanoutError(children),
                        null,
                        null);
            }
        }
    }

    private void finishRun(PipelineRun run, PipelineRunStatus status, String code, String message) {
        finalizer.finish(run, status, code, message);
    }
}
