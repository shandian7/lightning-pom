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
import com.lightningpom.core.security.PermissionContext;
import com.lightningpom.pipeline.core.pipeline.PipelineAdmissionStore;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineExecutionMode;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineStageStatus;
import com.lightningpom.pipeline.core.pipeline.PipelineStore;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.IntStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.dao.DataAccessException;

/**
 * Drives one short advancement of every run per scheduler tick: the queue sweep, the per-run lock and MDC
 * scope, the state router, and the linear, graph and dry-run drivers. Extracted from {@code PipelineExecutor}
 * so the executor owns composition and the scheduled entry point, while the tick's ordering - lock, refresh,
 * admission, heartbeat, cancel, snapshot, format - lives in one place.
 *
 * <p>Behaviour is unchanged: the 256-stripe drive lock, the tenant/run MDC keys, the per-candidate failure
 * isolation and the exact branch order all move with the code.
 */
final class PipelineTickDriver {

    private static final Logger LOG = LoggerFactory.getLogger(PipelineTickDriver.class);

    private static final int DRIVE_LOCK_COUNT = 256;

    private final Object[] driveLocks =
            IntStream.range(0, DRIVE_LOCK_COUNT).mapToObj(index -> new Object()).toArray();
    private final PipelineStore store;
    private final Clock clock;
    private final PipelineLeaseManager leases;
    private final RunAdmissionCoordinator admissionCoordinator;
    private final RunSnapshotLoader snapshotLoader;
    private final RunCancelConverger cancelConverger;
    private final PipelineGraphScheduler graphScheduler;
    private final PipelineStageLauncher launcher;
    private final PipelineStageDispatcher stageDispatcher;
    private final PipelineScriptFanoutDriver scriptFanouts;
    private final PipelineRunVerdictService verdict;
    private final PipelineRunFinalizer finalizer;
    private final PipelineMetrics metrics;
    private final PipelineSubPipelineCoordinator subPipelines;
    private final PipelineNotificationDispatcher notifications;
    private final PipelineStagePlanner planner;
    private final Supplier<PipelineAdmissionStore> admission;

    PipelineTickDriver(
            PipelineStore store,
            Clock clock,
            PipelineLeaseManager leases,
            RunAdmissionCoordinator admissionCoordinator,
            RunSnapshotLoader snapshotLoader,
            RunCancelConverger cancelConverger,
            PipelineGraphScheduler graphScheduler,
            PipelineStageLauncher launcher,
            PipelineStageDispatcher stageDispatcher,
            PipelineScriptFanoutDriver scriptFanouts,
            PipelineRunVerdictService verdict,
            PipelineRunFinalizer finalizer,
            PipelineMetrics metrics,
            PipelineSubPipelineCoordinator subPipelines,
            PipelineNotificationDispatcher notifications,
            PipelineStagePlanner planner,
            Supplier<PipelineAdmissionStore> admission) {
        this.store = store;
        this.clock = clock;
        this.leases = leases;
        this.admissionCoordinator = admissionCoordinator;
        this.snapshotLoader = snapshotLoader;
        this.cancelConverger = cancelConverger;
        this.graphScheduler = graphScheduler;
        this.launcher = launcher;
        this.stageDispatcher = stageDispatcher;
        this.scriptFanouts = scriptFanouts;
        this.verdict = verdict;
        this.finalizer = finalizer;
        this.metrics = metrics;
        this.subPipelines = subPipelines;
        this.notifications = notifications;
        this.planner = planner;
        this.admission = admission;
    }

    void drive() {
        PermissionContext.legacyEntry("scheduler.pipelineExecutor.drive", this::driveBody);
    }

    void sweep() {
        Instant now = clock.instant();
        subPipelines.replaySubRunEvents(now);
        notifications.retryDue(now);
        List<PipelineRun> queued = store.queuedRuns(now, 1000);
        PipelineAdmissionStore admissionStore = admission.get();
        if (admissionStore != null) {
            queued.sort(planner::compareQueuedRuns);
        }
        for (PipelineRun candidate : queued) {
            driveCandidate(candidate);
        }
        subPipelines.replayCrossTenantLinks(now);
        driveActiveRuns();
    }

    private void driveActiveRuns() {
        long cursor = 0;
        UUID cursorId = null;
        while (true) {
            List<PipelineRun> page = store.activeRuns(cursor, cursorId, 200);
            if (page.isEmpty()) {
                break;
            }
            for (PipelineRun candidate : page) {
                driveCandidate(candidate);
            }
            if (page.size() < 200) {
                break;
            }
            PipelineRun last = page.getLast();
            cursor = last.createdAt().toEpochMilli();
            cursorId = last.id();
        }
    }

    void driveRun(PipelineRun run) {
        if (run == null) {
            return;
        }
        try (MDC.MDCCloseable tenant =
                        MDC.putCloseable("tenantId", run.tenantId().toString());
                MDC.MDCCloseable runId = MDC.putCloseable("runId", run.id().toString())) {
            synchronized (driveLocks[Math.floorMod(run.id().hashCode(), DRIVE_LOCK_COUNT)]) {
                driveRunLocked(run);
            }
        }
    }

    private void driveBody() {
        Instant started = clock.instant();
        try {
            sweep();
        } catch (DataAccessException failure) {
            metrics.schedulerFailed(failure.getClass().getSimpleName());
            LOG.error("pipeline scheduler pass failed", failure);
        } finally {
            metrics.schedulerTick(Duration.between(started, clock.instant()));
        }
    }

    private void driveCandidate(PipelineRun candidate) {
        try {
            driveRun(candidate);
        } catch (RuntimeException e) {
            LOG.error("pipeline advancement failed for run {}", candidate.id(), e);
        }
    }

    private void driveRunLocked(PipelineRun run) {
        run = store.findRun(run.tenantId(), run.id()).orElse(run);
        Instant now = clock.instant();
        run = admissionCoordinator.advance(run, now);
        if (run == null || !isDrivable(run)) {
            return;
        }
        if (!leases.heartbeat(run, now)) {
            return;
        }
        if (run.cancelRequestedAt() != null) {
            cancelConverger.converge(run);
            return;
        }
        PipelineDefinitionSnapshot snapshot = snapshotLoader.load(run);
        if (snapshot != null) {
            driveSnapshot(run, snapshot, now);
        }
    }

    private static boolean isDrivable(PipelineRun run) {
        return run.status() == PipelineRunStatus.RUNNING
                || run.status() == PipelineRunStatus.CANCELLING
                || (run.status() == PipelineRunStatus.PAUSED && run.cancelRequestedAt() != null);
    }

    private void driveSnapshot(PipelineRun run, PipelineDefinitionSnapshot snapshot, Instant now) {
        int formatVersion = snapshot.options().formatVersion();
        if (formatVersion != 1 && formatVersion != 2) {
            finishRun(
                    run,
                    PipelineRunStatus.ABNORMAL,
                    "UNSUPPORTED_FORMAT",
                    "unsupported pipeline formatVersion " + formatVersion);
            return;
        }
        if (run.execution().executionMode() == PipelineExecutionMode.DRY_RUN
                || snapshot.executionMode() == PipelineExecutionMode.DRY_RUN) {
            driveDryRun(run, snapshot);
            return;
        }
        if (formatVersion == 2) {
            driveGraphRun(run, snapshot, now);
            return;
        }
        driveLinearRun(run, snapshot, now);
    }

    private void driveGraphRun(PipelineRun run, PipelineDefinitionSnapshot snapshot, Instant now) {
        if (run.cancelRequestedAt() == null
                && !now.isBefore(run.createdAt().plusSeconds(snapshot.options().runTimeoutSeconds()))) {
            store.requestRunTimeout(run.tenantId(), run.id(), now.plusSeconds(1), now);
            PipelineRun timedOut = store.findRun(run.tenantId(), run.id()).orElse(run);
            cancelConverger.convergeGraph(
                    timedOut, "RUN_TIMEOUT", "pipeline run deadline elapsed", "CANCELLED_BY_RUN_TIMEOUT");
            return;
        }
        graphScheduler.driveGraphRun(run, snapshot, now);
    }

    private void driveLinearRun(PipelineRun run, PipelineDefinitionSnapshot snapshot, Instant now) {
        List<PipelineStageSnapshot> stages = snapshot.stages().stream()
                .sorted(Comparator.comparingInt(PipelineStageSnapshot::positionIndex))
                .toList();
        List<PipelineStageRun> stageRuns = store.stages(run.tenantId(), run.id());
        Map<String, PipelineStageRun> byKey = indexTopLevelStages(stageRuns);
        for (int index = 0; index < stages.size(); ) {
            int groupEnd = parallelGroupEnd(stages, index);
            if (driveStageGroup(run, snapshot, stages, byKey, stageRuns, index, groupEnd, now)) {
                return;
            }
            index = groupEnd;
        }
        finishRunSummary(run, snapshot, stageRuns);
    }

    /** Indexes the target-less top-level stage rows by their stage key, the shape the linear walk looks up. */
    private static Map<String, PipelineStageRun> indexTopLevelStages(List<PipelineStageRun> stageRuns) {
        Map<String, PipelineStageRun> byKey = new LinkedHashMap<>();
        for (PipelineStageRun stage : stageRuns) {
            if (stage.targetKey().isEmpty()) {
                byKey.put(stage.stageKey(), stage);
            }
        }
        return byKey;
    }

    private static int parallelGroupEnd(List<PipelineStageSnapshot> stages, int index) {
        PipelineStageSnapshot first = stages.get(index);
        int groupEnd = index + 1;
        if (first.parallelGroup() == null || first.parallelGroup().isBlank()) {
            return groupEnd;
        }
        while (groupEnd < stages.size()
                && first.parallelGroup().equals(stages.get(groupEnd).parallelGroup())) {
            groupEnd++;
        }
        return groupEnd;
    }

    /** Drives one parallel group; returns true when the run must wait for a later tick. */
    private boolean driveStageGroup(
            PipelineRun run,
            PipelineDefinitionSnapshot snapshot,
            List<PipelineStageSnapshot> stages,
            Map<String, PipelineStageRun> byKey,
            List<PipelineStageRun> stageRuns,
            int from,
            int to,
            Instant now) {
        boolean pending = false;
        for (int position = from; position < to; position++) {
            PipelineStageSnapshot definition = stages.get(position);
            PipelineStageRun stage = byKey.get(definition.stageKey());
            if (stage != null && stage.isTerminal()) {
                continue;
            }
            if (scriptFanouts.isScriptFanout(definition)) {
                scriptFanouts.drive(run, definition);
                return true;
            }
            pending = true;
            if (stage == null) {
                launcher.createAndStart(run, snapshot, definition, stageRuns);
                return true;
            }
            if (stage.status() == PipelineStageStatus.QUEUED) {
                if (!store.startStage(
                        run.tenantId(),
                        stage.id(),
                        run.fencingToken(),
                        now,
                        now.plusSeconds(definition.timeoutSeconds()))) {
                    return true;
                }
            } else if (stage.status() == PipelineStageStatus.RUNNING) {
                stageDispatcher.observe(run, definition, stage);
            }
        }
        return pending;
    }

    private void driveDryRun(PipelineRun run, PipelineDefinitionSnapshot snapshot) {
        for (PipelineStageSnapshot definition : snapshot.stages()) {
            graphScheduler.createGraphTerminal(run, definition, PipelineStageStatus.SKIPPED, null, null, "DRY_RUN");
        }
        finishRun(run, PipelineRunStatus.SUCCEEDED, null, null);
    }

    private void finishRunSummary(PipelineRun run, PipelineDefinitionSnapshot snapshot, List<PipelineStageRun> stages) {
        PipelineRunVerdictService.Verdict result = verdict.summarize(run, snapshot, stages);
        finishRun(run, result.status(), result.errorCode(), result.errorMessage());
    }

    private void finishRun(PipelineRun run, PipelineRunStatus status, String code, String message) {
        finalizer.finish(run, status, code, message);
    }
}
