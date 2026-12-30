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

import com.lightningpom.pipeline.core.pipeline.PipelineAdmissionStore;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineQueueItem;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRowRole;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineStageStatus;
import com.lightningpom.pipeline.core.pipeline.PipelineStageStore;
import java.time.Instant;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Queue expiry, timed-out retry scheduling and admission of queued graph stages. */
final class GraphQueueDriver {

    private final PipelineStageStore stageStore;
    private final PipelineStagePlanner planner;
    private final PipelineGraphInstanceManager graphInstances;
    private final PipelineGraphScheduler.StageExecutionPort stages;
    private final PipelineGraphScheduler.GraphPolicyPort policy;
    private final GraphStageValues values;
    private final GraphLimits limits;
    private final GraphAttemptLauncher launcher;

    GraphQueueDriver(
            PipelineStageStore stageStore,
            PipelineStagePlanner planner,
            PipelineGraphInstanceManager graphInstances,
            PipelineGraphScheduler.StageExecutionPort stages,
            PipelineGraphScheduler.GraphPolicyPort policy,
            GraphStageValues values,
            GraphLimits limits,
            GraphAttemptLauncher launcher) {
        this.stageStore = stageStore;
        this.planner = planner;
        this.graphInstances = graphInstances;
        this.stages = stages;
        this.policy = policy;
        this.values = values;
        this.limits = limits;
        this.launcher = launcher;
    }

    private static PipelineStageSnapshot definitionIn(PipelineDefinitionSnapshot snapshot, String stageKey) {
        return snapshot.stages().stream()
                .filter(definition -> definition.stageKey().equals(stageKey))
                .findFirst()
                .orElse(null);
    }

    private static PipelineStageSnapshot definitionOf(PipelineRun run, PipelineStageRun stage) {
        return definitionIn(PipelinePayloads.definitionSnapshot(run), stage.stageKey());
    }

    void expireGraphQueues(PipelineRun run, List<PipelineStageRun> stageRuns, Instant now) {
        PipelineAdmissionStore admission = policy.admission();
        for (PipelineStageRun attempt : stageRuns) {
            if (attempt.rowRole() == PipelineStageRowRole.ATTEMPT
                    && attempt.status() == PipelineStageStatus.QUEUED
                    && attempt.execution().queueExpiresAt() != null
                    && !now.isBefore(attempt.execution().queueExpiresAt())) {
                if (admission != null) {
                    PipelineQueueItem item = admission
                            .findQueueItemForSubject(
                                    attempt.tenantId(), PipelineQueueItem.SubjectType.STAGE, attempt.id())
                            .orElse(null);
                    if (item != null && admission.expireQueueItem(attempt.tenantId(), item.id(), now)) {
                        planner.auditQueue(run, item, "pipeline.queue.expire", "QUEUE_EXPIRED", now);
                    }
                }
                stages.finishStage(
                        run,
                        definitionOf(run, attempt),
                        attempt,
                        PipelineStageStatus.CANCELLED,
                        "QUEUE_EXPIRED",
                        "stage admission queue expired",
                        "QUEUE_EXPIRED");
            }
        }
    }

    boolean scheduleTimedOutGraphRetries(
            PipelineRun run, PipelineDefinitionSnapshot snapshot, List<PipelineStageRun> stageRuns, Instant now) {
        boolean scheduled = false;
        for (PipelineStageRun aggregate : stageRuns) {
            if (aggregate.rowRole() != PipelineStageRowRole.AGGREGATE
                    || aggregate.status() != PipelineStageStatus.FAILED
                    || !"TIMEOUT".equals(aggregate.errorCode())
                    || aggregate.nextRetryAt() != null) {
                continue;
            }
            PipelineStageSnapshot definition = definitionIn(snapshot, aggregate.stageKey());
            PipelineStageRun attempt = stageRuns.stream()
                    .filter(stage -> stage.rowRole() == PipelineStageRowRole.ATTEMPT
                            && aggregate.id().equals(stage.aggregateStageRunId())
                            && stage.currentAttempt() == aggregate.currentAttempt())
                    .findFirst()
                    .orElse(null);
            if (definition == null
                    || attempt == null
                    || !values.shouldRetryGraph(run, definition, attempt, PipelineStageStatus.FAILED, "TIMEOUT")) {
                continue;
            }
            stageStore.updateStageAggregate(
                    run.tenantId(),
                    aggregate.id(),
                    PipelineStageStatus.QUEUED,
                    null,
                    null,
                    null,
                    aggregate.currentAttempt(),
                    now.plus(values.retryDelay(definition, aggregate.currentAttempt())),
                    "TIMEOUT",
                    aggregate.execution().outputsJson(),
                    null,
                    now);
            scheduled = true;
        }
        return scheduled;
    }

    boolean admitGraphQueue(
            PipelineRun run, PipelineDefinitionSnapshot snapshot, List<PipelineStageRun> stageRuns, Instant now) {
        List<PipelineStageRun> aggregates = stageRuns.stream()
                .filter(stage -> stage.rowRole() == PipelineStageRowRole.AGGREGATE
                        && stage.execution().parentStageRunId() == null)
                .toList();
        Set<UUID> starting = new HashSet<>();
        boolean started = false;
        for (PipelineStageRun aggregate : queuedAggregates(stageRuns)) {
            if (aggregate.nextRetryAt() != null) {
                continue;
            }
            if (admitOne(run, snapshot, stageRuns, aggregates, starting, aggregate, now)) {
                started = true;
            }
        }
        return started;
    }

    private static List<PipelineStageRun> queuedAggregates(List<PipelineStageRun> stageRuns) {
        return stageRuns.stream()
                .filter(stage -> stage.rowRole() == PipelineStageRowRole.AGGREGATE
                        && stage.status() == PipelineStageStatus.QUEUED)
                .sorted(Comparator.comparingInt(
                                (PipelineStageRun stage) -> stage.execution().priority())
                        .thenComparing(stage -> stage.execution().queuedAt() == null
                                ? stage.createdAt()
                                : stage.execution().queuedAt())
                        .thenComparing(PipelineStageRun::id))
                .toList();
    }

    /** Admits one queued aggregate, reporting whether it moved (started, or failed on a gone reference). */
    private boolean admitOne(
            PipelineRun run,
            PipelineDefinitionSnapshot snapshot,
            List<PipelineStageRun> stageRuns,
            List<PipelineStageRun> aggregates,
            Set<UUID> starting,
            PipelineStageRun aggregate,
            Instant now) {
        PipelineStageRun attempt = attemptOf(stageRuns, aggregate);
        PipelineStageSnapshot definition = definitionIn(snapshot, aggregate.stageKey());
        if (attempt == null || definition == null) {
            return false;
        }
        PipelineStageSnapshot attemptDefinition = graphInstances.instanceDefinition(definition, attempt);
        if (!planner.stageManuallyAdmitted(attempt)
                && !limits.canStartGraphStage(run, snapshot, attemptDefinition, stageRuns, starting, attempt)) {
            return false;
        }
        Resolved resolved;
        try {
            resolved = stages.resolveGraph(run, attemptDefinition, aggregates);
        } catch (PipelineExecutor.ReferenceGoneException failure) {
            stages.finishStage(
                    run,
                    attemptDefinition,
                    attempt,
                    PipelineStageStatus.FAILED,
                    "REFERENCE_GONE",
                    PipelineExecutor.bounded(failure.getMessage()),
                    null);
            return true;
        }
        launcher.startGraphAttempt(run, attemptDefinition, aggregate, attempt, resolved, stageRuns, now, false);
        starting.add(attempt.id());
        return true;
    }

    private static PipelineStageRun attemptOf(List<PipelineStageRun> stageRuns, PipelineStageRun aggregate) {
        return stageRuns.stream()
                .filter(stage -> stage.rowRole() == PipelineStageRowRole.ATTEMPT
                        && aggregate.id().equals(stage.aggregateStageRunId())
                        && stage.currentAttempt() == aggregate.currentAttempt())
                .findFirst()
                .orElse(null);
    }
}
