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

import com.lightningpom.core.pipeline.PipelineApprovalPolicy;
import com.lightningpom.core.pipeline.PipelineStageKind;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineGraphPlanner;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineRunQueries;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRowRole;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineStageStatus;
import com.lightningpom.pipeline.core.pipeline.PipelineStageStore;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Writes graph stage rows for ready waves, terminals, retries and dependency actions. */
final class GraphStructureWriter {

    private final PipelineStageStore stageStore;
    private final PipelineRunQueries runQueries;
    private final UnitOfWork unitOfWork;
    private final Clock clock;
    private final PipelineMetrics metrics;
    private final PipelineGraphInstanceManager graphInstances;
    private final PipelineCancellationDispatcher cancellations;
    private final PipelineGraphScheduler.RunLifecyclePort runs;
    private final PipelineGraphScheduler.StageExecutionPort stages;
    private final GraphStageValues values;
    private final GraphAttemptLauncher launcher;

    GraphStructureWriter(
            PipelineStageStore stageStore,
            PipelineRunQueries runQueries,
            UnitOfWork unitOfWork,
            Clock clock,
            PipelineMetrics metrics,
            PipelineStagePlanner planner,
            PipelineGraphInstanceManager graphInstances,
            PipelineCancellationDispatcher cancellations,
            PipelineGraphScheduler.RunLifecyclePort runs,
            PipelineGraphScheduler.StageExecutionPort stages,
            GraphStageValues values,
            GraphAttemptLauncher launcher) {
        this.stageStore = stageStore;
        this.runQueries = runQueries;
        this.unitOfWork = unitOfWork;
        this.clock = clock;
        this.metrics = metrics;
        this.graphInstances = graphInstances;
        this.cancellations = cancellations;
        this.runs = runs;
        this.stages = stages;
        this.values = values;
        this.launcher = launcher;
    }

    private static List<PipelineStageRun> aggregatesOf(List<PipelineStageRun> stageRuns) {
        return stageRuns.stream()
                .filter(stage -> stage.rowRole() == PipelineStageRowRole.AGGREGATE
                        && stage.execution().parentStageRunId() == null)
                .toList();
    }

    void startReadyWave(
            PipelineRun run,
            PipelineDefinitionSnapshot snapshot,
            List<PipelineGraphPlanner.Ready> readyStages,
            Instant now) {
        for (PipelineGraphPlanner.Ready ready : readyStages) {
            if (startOneReady(run, snapshot, ready, now)) {
                return;
            }
        }
    }

    /** Starts one ready stage; returns true when the whole wave must stop (pipeline approval barrier). */
    private boolean startOneReady(
            PipelineRun run, PipelineDefinitionSnapshot snapshot, PipelineGraphPlanner.Ready ready, Instant now) {
        List<PipelineStageRun> stageRuns = stageStore.stages(run.tenantId(), run.id());
        boolean alreadyCreated = stageRuns.stream()
                .anyMatch(stage -> stage.rowRole() == PipelineStageRowRole.AGGREGATE
                        && stage.stageKey().equals(ready.definition().stageKey()));
        if (ready.attempt() == 1 && alreadyCreated) {
            return false;
        }
        boolean pipelineBarrier = isPipelineBarrier(ready.definition());
        if (pipelineBarrier && runningKeyCount(stageRuns) > 0) {
            return true;
        }
        List<PipelineStageRun> aggregates = aggregatesOf(stageRuns);
        if (ready.attempt() > 1) {
            if (graphInstances.isGraphInstanceStage(ready.definition())) {
                graphInstances.restartGraphInstanceStage(run, ready, aggregates, stageRuns, now);
            } else {
                launcher.startGraphRetry(run, ready, aggregates, stageRuns, now);
            }
        } else {
            createGraphStage(run, snapshot, ready, aggregates, stageRuns, now);
        }
        return pipelineBarrier;
    }

    private static boolean isPipelineBarrier(PipelineStageSnapshot definition) {
        return definition.kind() == PipelineStageKind.APPROVAL
                && definition.orchestration().approval() != null
                && definition.orchestration().approval().scope() == PipelineApprovalPolicy.Scope.PIPELINE;
    }

    private static long runningKeyCount(List<PipelineStageRun> stageRuns) {
        return stageRuns.stream()
                .filter(stage -> stage.rowRole() == PipelineStageRowRole.ATTEMPT
                        && stage.status() == PipelineStageStatus.RUNNING)
                .map(PipelineStageRun::stageKey)
                .distinct()
                .count();
    }

    void createGraphTerminal(
            PipelineRun run,
            PipelineStageSnapshot definition,
            PipelineStageStatus status,
            String code,
            String message,
            String reason) {
        List<PipelineStageRun> rows = stageStore.stages(run.tenantId(), run.id());
        PipelineStageRun existing = rows.stream()
                .filter(stage -> stage.rowRole() == PipelineStageRowRole.AGGREGATE
                        && stage.execution().parentStageRunId() == null
                        && stage.stageKey().equals(definition.stageKey()))
                .findFirst()
                .orElse(null);
        if (existing != null) {
            if (existing.status() == PipelineStageStatus.PENDING) {
                stageStore.updateStageAggregate(
                        run.tenantId(),
                        existing.id(),
                        status,
                        code,
                        message,
                        reason,
                        existing.currentAttempt(),
                        null,
                        code,
                        "{}",
                        clock.instant(),
                        clock.instant());
            }
            return;
        }
        Instant now = clock.instant();
        PipelineStageRun aggregate = values.graphAggregate(run, definition, status, code, message, reason, now);
        unitOfWork.run(() -> stageStore.createStage(aggregate, run.fencingToken()));
    }

    void createGraphStage(
            PipelineRun run,
            PipelineDefinitionSnapshot snapshot,
            PipelineGraphPlanner.Ready ready,
            List<PipelineStageRun> aggregates,
            List<PipelineStageRun> stageRuns,
            Instant now) {
        PipelineStageSnapshot definition = ready.definition();
        if (graphInstances.isGraphInstanceStage(definition)) {
            graphInstances.createGraphInstanceStage(run, snapshot, ready, stageRuns, now);
            return;
        }
        if (definition.orchestration().concurrencyKey() != null
                && !definition.orchestration().concurrencyKey().isBlank()
                && values.graphConcurrencyKey(run, definition) == null) {
            metrics.expressionError();
            createGraphTerminal(
                    run,
                    definition,
                    PipelineStageStatus.FAILED,
                    "EXPRESSION_ERROR",
                    "stage concurrency key could not be resolved",
                    null);
            runs.driveRun(run);
            return;
        }
        Resolved resolved;
        try {
            resolved = stages.resolveGraph(run, definition, aggregates);
        } catch (PipelineExecutor.ReferenceGoneException failure) {
            createGraphTerminal(
                    run,
                    definition,
                    PipelineStageStatus.FAILED,
                    "REFERENCE_GONE",
                    PipelineExecutor.bounded(failure.getMessage()),
                    null);
            runs.driveRun(run);
            return;
        }
        PipelineStageRun aggregate =
                values.graphAggregate(run, definition, PipelineStageStatus.QUEUED, null, null, null, now);
        PipelineStageRun attempt = values.graphAttempt(run, definition, aggregate, resolved, 1, now);
        unitOfWork.run(() -> {
            stageStore.createStage(aggregate, run.fencingToken());
            stageStore.createStage(attempt, run.fencingToken());
            stageStore.setStageGraphState(
                    run.tenantId(), aggregate.id(), ready.conditionResult(), ready.joinResult(), now);
        });
        launcher.startGraphAttempt(run, definition, aggregate, attempt, resolved, stageRuns, now);
    }

    boolean applyDependencyActions(PipelineRun run, List<PipelineGraphPlanner.DependencyAction> actions, Instant now) {
        for (PipelineGraphPlanner.DependencyAction action : actions) {
            if (applyOneDependencyAction(run, action, now)) {
                return true;
            }
        }
        return false;
    }

    private boolean applyOneDependencyAction(
            PipelineRun run, PipelineGraphPlanner.DependencyAction action, Instant now) {
        PipelineStageSnapshot definition = action.definition();
        List<PipelineStageRun> rows = stageStore.stages(run.tenantId(), run.id());
        PipelineStageRun aggregate = rootAggregate(rows, definition.stageKey());
        if (aggregate == null) {
            createGraphTerminal(
                    run,
                    definition,
                    action.cancel() ? PipelineStageStatus.CANCELLED : PipelineStageStatus.SKIPPED,
                    null,
                    null,
                    action.reason());
            return true;
        }
        if (aggregate.isTerminal()) {
            return false;
        }
        PipelineStageRun attempt = currentAttemptRow(rows, aggregate);
        if (attempt != null && attempt.status() == PipelineStageStatus.RUNNING && action.cancel()) {
            if (stageStore.requestStageCancel(
                    run.tenantId(), attempt.id(), UUID.randomUUID().toString(), now)) {
                cancellations.dispatch(
                        runQueries.findRun(run.tenantId(), run.id()).orElse(run));
                return true;
            }
            return false;
        }
        if (isPendingAttempt(attempt)) {
            stages.finishStage(run, definition, attempt, cancelledOrSkipped(action), null, null, action.reason());
            return true;
        }
        if (attempt == null) {
            return updateCancelledAggregate(run, aggregate, action, now);
        }
        return false;
    }

    private static PipelineStageStatus cancelledOrSkipped(PipelineGraphPlanner.DependencyAction action) {
        return action.cancel() ? PipelineStageStatus.CANCELLED : PipelineStageStatus.SKIPPED;
    }

    private boolean updateCancelledAggregate(
            PipelineRun run, PipelineStageRun aggregate, PipelineGraphPlanner.DependencyAction action, Instant now) {
        return stageStore.updateStageAggregate(
                run.tenantId(),
                aggregate.id(),
                cancelledOrSkipped(action),
                null,
                null,
                action.reason(),
                aggregate.currentAttempt(),
                null,
                aggregate.execution().lastFailureCode(),
                aggregate.execution().outputsJson(),
                now,
                now);
    }

    private static boolean isPendingAttempt(PipelineStageRun attempt) {
        return attempt != null
                && (attempt.status() == PipelineStageStatus.QUEUED
                        || attempt.status() == PipelineStageStatus.WAITING_APPROVAL);
    }

    private static PipelineStageRun rootAggregate(List<PipelineStageRun> rows, String stageKey) {
        return rows.stream()
                .filter(stage -> stage.rowRole() == PipelineStageRowRole.AGGREGATE
                        && stage.stageKey().equals(stageKey)
                        && stage.execution().parentStageRunId() == null)
                .findFirst()
                .orElse(null);
    }

    private static PipelineStageRun currentAttemptRow(List<PipelineStageRun> rows, PipelineStageRun aggregate) {
        return rows.stream()
                .filter(stage -> stage.rowRole() == PipelineStageRowRole.ATTEMPT
                        && aggregate.id().equals(stage.aggregateStageRunId())
                        && stage.currentAttempt() == aggregate.currentAttempt())
                .findFirst()
                .orElse(null);
    }
}
