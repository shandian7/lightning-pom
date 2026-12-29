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

import com.lightningpom.core.pipeline.PipelineConcurrency;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.pipeline.core.pipeline.PipelineAdmissionStore;
import com.lightningpom.pipeline.core.pipeline.PipelineGraphPlanner;
import com.lightningpom.pipeline.core.pipeline.PipelineQueueItem;
import com.lightningpom.pipeline.core.pipeline.PipelineQueueState;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineStageStatus;
import com.lightningpom.pipeline.core.pipeline.PipelineStageStore;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.slf4j.MDC;

/** Starts admitted graph attempts, queues them under limits or applies the configured limit policy. */
final class GraphAttemptLauncher {

    private final PipelineStageStore stageStore;
    private final UnitOfWork unitOfWork;
    private final PipelineMetrics metrics;
    private final PipelineStagePlanner planner;
    private final PipelineGraphScheduler.RunLifecyclePort runs;
    private final PipelineGraphScheduler.StageExecutionPort stages;
    private final PipelineGraphScheduler.GraphPolicyPort policy;
    private final GraphStageValues values;
    private final GraphLimits limits;
    private ObservationRegistry observations;

    GraphAttemptLauncher(
            PipelineStageStore stageStore,
            UnitOfWork unitOfWork,
            Clock clock,
            PipelineMetrics metrics,
            PipelineStagePlanner planner,
            PipelineGraphScheduler.RunLifecyclePort runs,
            PipelineGraphScheduler.StageExecutionPort stages,
            PipelineGraphScheduler.GraphPolicyPort policy,
            GraphStageValues values,
            GraphLimits limits) {
        this.stageStore = stageStore;
        this.unitOfWork = unitOfWork;
        this.metrics = metrics;
        this.planner = planner;
        this.runs = runs;
        this.stages = stages;
        this.policy = policy;
        this.values = values;
        this.limits = limits;
    }

    private static PipelineStageSnapshot definitionOf(PipelineRun run, PipelineStageRun stage) {
        return PipelinePayloads.definitionSnapshot(run).stages().stream()
                .filter(definition -> definition.stageKey().equals(stage.stageKey()))
                .findFirst()
                .orElse(null);
    }

    void configureObservations(ObservationRegistry observations) {
        this.observations = observations;
    }

    void startGraphRetry(
            PipelineRun run,
            PipelineGraphPlanner.Ready ready,
            List<PipelineStageRun> aggregates,
            List<PipelineStageRun> stageRuns,
            Instant now) {
        PipelineStageRun aggregate = aggregates.stream()
                .filter(stage -> stage.stageKey().equals(ready.definition().stageKey()))
                .findFirst()
                .orElseThrow();
        Resolved resolved;
        try {
            resolved = stages.resolve(run, ready.definition(), aggregates);
        } catch (RuntimeException failure) {
            stages.finishStage(
                    run,
                    ready.definition(),
                    aggregate,
                    PipelineStageStatus.FAILED,
                    "REFERENCE_GONE",
                    PipelineExecutor.bounded(failure.getMessage()),
                    null);
            return;
        }
        PipelineStageRun attempt =
                values.graphAttempt(run, ready.definition(), aggregate, resolved, ready.attempt(), now);
        unitOfWork.run(() -> {
            stageStore.createStage(attempt, run.fencingToken());
            stageStore.updateStageAggregate(
                    run.tenantId(),
                    aggregate.id(),
                    PipelineStageStatus.QUEUED,
                    null,
                    null,
                    null,
                    ready.attempt(),
                    null,
                    aggregate.execution().lastFailureCode(),
                    aggregate.execution().outputsJson(),
                    null,
                    now);
        });
        startGraphAttempt(run, ready.definition(), aggregate, attempt, resolved, stageRuns, now);
    }

    void startGraphAttempt(
            PipelineRun run,
            PipelineStageSnapshot definition,
            PipelineStageRun aggregate,
            PipelineStageRun attempt,
            Resolved resolved,
            List<PipelineStageRun> stageRuns,
            Instant now) {
        startGraphAttempt(run, definition, aggregate, attempt, resolved, stageRuns, now, true);
    }

    void startGraphAttempt(
            PipelineRun run,
            PipelineStageSnapshot definition,
            PipelineStageRun aggregate,
            PipelineStageRun attempt,
            Resolved resolved,
            List<PipelineStageRun> stageRuns,
            Instant now,
            boolean advance) {
        PipelineAdmissionStore admission = policy.admission();
        PipelineQueueItem priorQueueItem = planner.stageQueueItem(attempt);
        boolean manuallyAdmitted = priorQueueItem != null && priorQueueItem.state() == PipelineQueueItem.State.ADMITTED;
        boolean capacityAvailable = manuallyAdmitted
                || limits.canStartGraphStage(
                        run, PipelinePayloads.definitionSnapshot(run), definition, stageRuns, Set.of(), attempt);
        if (!capacityAvailable) {
            applyStageLimitPolicy(run, definition, aggregate, attempt, now);
            return;
        }
        boolean started = unitOfWork.run(
                () -> startAttemptTransaction(run, definition, aggregate, attempt, now, manuallyAdmitted, admission));
        if (!started) {
            applyStageLimitPolicy(run, definition, aggregate, attempt, now);
            return;
        }
        if (priorQueueItem != null && priorQueueItem.state() != PipelineQueueItem.State.ADMITTED) {
            metrics.queueWaited(Duration.between(priorQueueItem.queuedAt(), now));
        }
        try (MDC.MDCCloseable stageRunId =
                        MDC.putCloseable("stageRunId", attempt.id().toString());
                MDC.MDCCloseable attemptNo = MDC.putCloseable("attempt", Integer.toString(attempt.currentAttempt()));
                MDC.MDCCloseable instanceKey =
                        MDC.putCloseable("instanceKey", attempt.execution().instanceKey())) {
            executeObserved(run, definition, attempt, resolved, advance);
        }
        if (advance) {
            runs.driveRun(run);
        }
    }

    private static String attemptLockKey(PipelineStageRun attempt) {
        String concurrencyKey = attempt.execution().concurrencyKey();
        return concurrencyKey == null || concurrencyKey.isBlank() ? "stage:" + attempt.stageKey() : concurrencyKey;
    }

    private boolean startAttemptTransaction(
            PipelineRun run,
            PipelineStageSnapshot definition,
            PipelineStageRun aggregate,
            PipelineStageRun attempt,
            Instant now,
            boolean manuallyAdmitted,
            PipelineAdmissionStore admission) {
        if (admission != null) {
            admission.lockAdmission(run.tenantId());
            if (!manuallyAdmitted && !planner.stageCapacityAvailable(run)) {
                return false;
            }
            planner.ensureStageQueueItem(run, attempt, now);
        }
        PipelineQueueItem queueItem = planner.stageQueueItem(attempt);
        boolean automaticAdmission = queueItem != null && queueItem.state() != PipelineQueueItem.State.ADMITTED;
        if (!planner.admitStageQueueItem(attempt, now)) {
            return false;
        }
        String lockKey = attemptLockKey(attempt);
        if (!acquireAttemptLock(admission, run, attempt.id(), lockKey, planner.stageHolderLimit(run), now)) {
            return false;
        }
        if (!stageStore.startStage(
                run.tenantId(), attempt.id(), run.fencingToken(), now, now.plusSeconds(definition.timeoutSeconds()))) {
            releaseAttemptLock(admission, run, attempt.id(), lockKey, now);
            throw new IllegalStateException("graph attempt could not start under the current lease");
        }
        stageStore.updateStageAggregate(
                run.tenantId(),
                aggregate.id(),
                PipelineStageStatus.RUNNING,
                null,
                null,
                null,
                attempt.currentAttempt(),
                null,
                aggregate.execution().lastFailureCode(),
                aggregate.execution().outputsJson(),
                null,
                now);
        if (automaticAdmission && queueItem != null) {
            planner.auditQueue(run, queueItem, "pipeline.queue.admit", "ADMITTED", now);
        }
        return true;
    }

    private static boolean acquireAttemptLock(
            PipelineAdmissionStore admission,
            PipelineRun run,
            UUID attemptId,
            String lockKey,
            int holderLimit,
            Instant now) {
        if (admission == null || lockKey == null || lockKey.isBlank()) {
            return true;
        }
        return admission.acquireResourceLock(
                run.tenantId(), lockKey, PipelineQueueItem.SubjectType.STAGE, attemptId, holderLimit, now);
    }

    private static void releaseAttemptLock(
            PipelineAdmissionStore admission, PipelineRun run, UUID attemptId, String lockKey, Instant now) {
        if (admission != null && lockKey != null && !lockKey.isBlank()) {
            admission.releaseResourceLock(run.tenantId(), lockKey, attemptId, now);
        }
    }

    private void executeObserved(
            PipelineRun run,
            PipelineStageSnapshot definition,
            PipelineStageRun attempt,
            Resolved resolved,
            boolean advance) {
        if (observations == null) {
            stages.execute(run, definition, attempt, resolved, advance);
            return;
        }
        Observation observation = Observation.createNotStarted("pipeline.stage", observations)
                .lowCardinalityKeyValue("kind", definition.kind().name())
                .lowCardinalityKeyValue("stage", definition.stageKey())
                .lowCardinalityKeyValue("attempt", Integer.toString(attempt.currentAttempt()));
        /*
         * Start explicitly before opening the scope. Relying on openScope() to start a not-started observation
         * leaves the meter handler without its Timer.Sample in some nested-observation paths, and onStop then
         * fails the whole sweep with "Context does not have an entry for key [Timer$Sample]" - which stopped a
         * retried stage from ever being advanced.
         */
        observation.start();
        try (Observation.Scope scope = observation.openScope()) {
            stages.execute(run, definition, attempt, resolved, advance);
        } finally {
            observation.stop();
        }
    }

    private void applyStageLimitPolicy(
            PipelineRun run,
            PipelineStageSnapshot definition,
            PipelineStageRun aggregate,
            PipelineStageRun attempt,
            Instant now) {
        PipelineConcurrency concurrency = planner.runConcurrency(run);
        PipelineConcurrency.OnLimit onLimit =
                concurrency == null ? PipelineConcurrency.OnLimit.QUEUE : concurrency.onLimit();
        if (onLimit == PipelineConcurrency.OnLimit.SKIP) {
            stages.finishStage(run, definition, attempt, PipelineStageStatus.SKIPPED, null, null, "QUEUE_SKIPPED");
        } else if (onLimit == PipelineConcurrency.OnLimit.FAIL) {
            stages.finishStage(
                    run,
                    definition,
                    attempt,
                    PipelineStageStatus.FAILED,
                    "PIPELINE_CONCURRENCY_LIMIT",
                    "stage admission limit reached",
                    "PIPELINE_CONCURRENCY_LIMIT");
        } else {
            queueGraphAttempt(run, aggregate, attempt, now);
        }
    }

    private void queueGraphAttempt(PipelineRun run, PipelineStageRun aggregate, PipelineStageRun attempt, Instant now) {
        PipelineAdmissionStore admission = policy.admission();
        boolean queued = unitOfWork.run(() -> {
            if (admission != null) {
                admission.lockAdmission(run.tenantId());
                if (admission.countWaitingQueueItems(run.tenantId()) >= policy.queueMaxDepth()) {
                    return false;
                }
            }
            planner.ensureStageQueueItem(run, attempt, now);
            stageStore.queueStage(
                    run.tenantId(),
                    attempt.id(),
                    PipelineQueueState.WAITING,
                    now,
                    now.plusSeconds(planner.queueTtlSeconds(run)),
                    UUID.randomUUID().toString(),
                    now.plusSeconds(30),
                    now);
            stageStore.updateStageAggregate(
                    run.tenantId(),
                    aggregate.id(),
                    PipelineStageStatus.QUEUED,
                    null,
                    null,
                    null,
                    attempt.currentAttempt(),
                    null,
                    aggregate.execution().lastFailureCode(),
                    aggregate.execution().outputsJson(),
                    null,
                    now);
            return true;
        });
        if (!queued) {
            stages.finishStage(
                    run,
                    definitionOf(run, attempt),
                    attempt,
                    PipelineStageStatus.FAILED,
                    "PIPELINE_QUEUE_FULL",
                    "tenant pipeline queue is full",
                    "PIPELINE_QUEUE_FULL");
            return;
        }
        if (admission != null) {
            metrics.queueDepth(run.tenantId(), admission.countWaitingQueueItems(run.tenantId()));
        }
    }
}
