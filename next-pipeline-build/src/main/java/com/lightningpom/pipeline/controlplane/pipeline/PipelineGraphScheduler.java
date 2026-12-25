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

import com.lightningpom.core.pipeline.PipelineFeatures;
import com.lightningpom.core.pipeline.PipelineParameter;
import com.lightningpom.core.pipeline.PipelineRunStatus;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.pipeline.core.pipeline.PipelineAdmissionStore;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineGraphPlanner;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageExecution;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRowRole;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineStageStatus;
import com.lightningpom.pipeline.core.pipeline.PipelineStore;
import io.micrometer.observation.ObservationRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.ObjectMapper;

/**
 * Drives v2 DAG pipeline runs: evaluates readiness and dependency actions, enforces concurrency/queue
 * admission, schedules retries, and evaluates stage output and retry expressions.
 */
final class PipelineGraphScheduler {

    /** Run-level moves the scheduler cannot make itself without owning the executor's finalizer. */
    interface RunLifecyclePort {
        void driveRun(PipelineRun run);

        void finishRun(PipelineRun run, PipelineRunStatus status, String code, String message);

        void finishRunSummary(PipelineRun run, PipelineDefinitionSnapshot snapshot, List<PipelineStageRun> stages);
    }

    /** Stage-level work that needs the dispatcher, the row builder or the reference resolver. */
    interface StageExecutionPort {
        void execute(
                PipelineRun run,
                PipelineStageSnapshot definition,
                PipelineStageRun stage,
                Resolved resolved,
                boolean advance);

        void observe(PipelineRun run, PipelineStageSnapshot definition, PipelineStageRun stage);

        Resolved resolveGraph(PipelineRun run, PipelineStageSnapshot definition, List<PipelineStageRun> existing);

        Resolved resolve(PipelineRun run, PipelineStageSnapshot definition, List<PipelineStageRun> existing);

        boolean finishStage(
                PipelineRun run,
                PipelineStageSnapshot definition,
                PipelineStageRun stage,
                PipelineStageStatus status,
                String code,
                String message,
                String reason);

        PipelineStageRun stageAttempt(
                PipelineRun run,
                PipelineStageSnapshot definition,
                String targetKey,
                Resolved resolved,
                int attempt,
                Instant now,
                PipelineStageExecution execution);
    }

    /** Live admission and expression settings; read on every tick instead of copied at construction. */
    interface GraphPolicyPort {
        PipelineFeatures features();

        Duration expressionTimeout();

        PipelineAdmissionStore admission();

        int queueMaxDepth();
    }

    private final PipelineStore store;
    private final PipelineMetrics metrics;
    private final PipelineGraphInstanceManager graphInstances;
    private final RunLifecyclePort runs;
    private final StageExecutionPort stages;
    private final GraphPolicyPort policy;
    private final GraphStageValues values;
    private final GraphAttemptLauncher launcher;
    private final GraphQueueDriver queue;
    private final GraphStructureWriter writer;

    PipelineGraphScheduler(
            PipelineStore store,
            UnitOfWork unitOfWork,
            Clock clock,
            ObjectMapper mapper,
            PipelineMetrics metrics,
            PipelineCancellationDispatcher cancellations,
            PipelineStagePlanner planner,
            PipelineGraphInstanceManager graphInstances,
            RunLifecyclePort runs,
            StageExecutionPort stages,
            GraphPolicyPort policy) {
        this.store = store;
        this.metrics = metrics;
        this.graphInstances = graphInstances;
        this.runs = runs;
        this.stages = stages;
        this.policy = policy;
        this.values = new GraphStageValues(store, store, clock, mapper, planner, stages, policy);
        GraphLimits limits = new GraphLimits(planner, graphInstances, values);
        this.launcher = new GraphAttemptLauncher(
                store, unitOfWork, clock, metrics, planner, runs, stages, policy, values, limits);
        this.queue = new GraphQueueDriver(store, planner, graphInstances, stages, policy, values, limits, launcher);
        this.writer = new GraphStructureWriter(
                store,
                store,
                unitOfWork,
                clock,
                metrics,
                planner,
                graphInstances,
                cancellations,
                runs,
                stages,
                values,
                launcher);
    }

    void driveGraphRun(PipelineRun run, PipelineDefinitionSnapshot snapshot, Instant now) {
        List<PipelineStageRun> stageRuns = store.stages(run.tenantId(), run.id());
        queue.expireGraphQueues(run, stageRuns, now);
        stageRuns = store.stages(run.tenantId(), run.id());
        if (queue.scheduleTimedOutGraphRetries(run, snapshot, stageRuns, now)) {
            return;
        }
        graphInstances.rollupGraphInstances(run, snapshot, stageRuns, now);
        stageRuns = store.stages(run.tenantId(), run.id());
        if (queue.admitGraphQueue(run, snapshot, stageRuns, now)) {
            return;
        }
        observeRunningAttempts(run, snapshot, stageRuns);
        stageRuns = store.stages(run.tenantId(), run.id());
        graphInstances.rollupGraphInstances(run, snapshot, stageRuns, now);
        stageRuns = store.stages(run.tenantId(), run.id());
        if (graphInstances.advanceGraphLoops(run, snapshot, stageRuns, now)) {
            runs.driveRun(run);
            return;
        }
        if (graphInstances.startDueGraphInstanceRetries(run, snapshot, stageRuns, now)) {
            runs.driveRun(run);
            return;
        }
        PipelineGraphPlanner.Plan plan = planGraph(run, snapshot, stageRuns, now);
        if (!plan.dependencyActions().isEmpty() && writer.applyDependencyActions(run, plan.dependencyActions(), now)) {
            runs.driveRun(run);
            return;
        }
        if (recordPlanFailuresAndSkips(run, plan)) {
            runs.driveRun(run);
            return;
        }
        if (!plan.ready().isEmpty()) {
            writer.startReadyWave(run, snapshot, plan.ready(), now);
            return;
        }
        List<PipelineStageRun> aggregates = aggregatesOf(stageRuns);
        if (aggregates.stream().allMatch(PipelineStageRun::isTerminal)
                && aggregates.size() == snapshot.stages().size()) {
            runs.finishRunSummary(run, snapshot, aggregates);
        } else if (plan.stalled()) {
            metrics.graphBlocked("GRAPH_STALLED");
            runs.finishRun(run, PipelineRunStatus.ABNORMAL, "GRAPH_STALLED", "graph has no runnable or waiting stage");
        }
    }

    private void observeRunningAttempts(
            PipelineRun run, PipelineDefinitionSnapshot snapshot, List<PipelineStageRun> stageRuns) {
        for (PipelineStageRun attempt : stageRuns) {
            if (attempt.rowRole() == PipelineStageRowRole.ATTEMPT && attempt.status() == PipelineStageStatus.RUNNING) {
                PipelineStageSnapshot definition = definition(snapshot, attempt.stageKey());
                if (definition != null) {
                    stages.observe(run, definition, attempt);
                }
            }
        }
    }

    private PipelineGraphPlanner.Plan planGraph(
            PipelineRun run, PipelineDefinitionSnapshot snapshot, List<PipelineStageRun> stageRuns, Instant now) {
        List<PipelineStageRun> aggregates = aggregatesOf(stageRuns);
        Map<String, Map<String, Object>> outputs = graphOutputs(aggregates);
        Map<String, Object> parameters = graphParameters(run);
        PipelineGraphPlanner.Plan plan = PipelineGraphPlanner.plan(
                snapshot,
                aggregates,
                outputs,
                parameters,
                run.id(),
                run.triggerSource(),
                run.execution().chainDepth(),
                now,
                ZoneId.systemDefault(),
                policy.features(),
                policy.expressionTimeout());
        metrics.readyStages(plan.ready().size());
        return plan;
    }

    private static List<PipelineStageRun> aggregatesOf(List<PipelineStageRun> stageRuns) {
        return stageRuns.stream()
                .filter(stage -> stage.rowRole() == PipelineStageRowRole.AGGREGATE
                        && stage.execution().parentStageRunId() == null)
                .toList();
    }

    /** Records planner failures and skipped branches as terminal rows; returns whether anything was written. */
    private boolean recordPlanFailuresAndSkips(PipelineRun run, PipelineGraphPlanner.Plan plan) {
        for (PipelineGraphPlanner.Failure failure : plan.failures()) {
            createGraphTerminal(
                    run, failure.definition(), PipelineStageStatus.FAILED, failure.code(), failure.message(), null);
        }
        for (PipelineGraphPlanner.Skip skip : plan.skipped()) {
            createGraphTerminal(run, skip.definition(), PipelineStageStatus.SKIPPED, null, null, skip.reason());
        }
        return !plan.failures().isEmpty() || !plan.skipped().isEmpty();
    }

    void configureObservations(ObservationRegistry observations) {
        launcher.configureObservations(observations);
    }

    private static PipelineStageSnapshot definition(PipelineDefinitionSnapshot snapshot, String stageKey) {
        return snapshot.stages().stream()
                .filter(definition -> definition.stageKey().equals(stageKey))
                .findFirst()
                .orElse(null);
    }

    void createGraphTerminal(
            PipelineRun run,
            PipelineStageSnapshot definition,
            PipelineStageStatus status,
            String code,
            String message,
            String reason) {
        writer.createGraphTerminal(run, definition, status, code, message, reason);
    }

    PipelineStageRun graphAggregate(
            PipelineRun run,
            PipelineStageSnapshot definition,
            PipelineStageStatus status,
            String code,
            String message,
            String reason,
            Instant now) {
        return values.graphAggregate(run, definition, status, code, message, reason, now);
    }

    PipelineStageRun graphAggregate(
            PipelineRun run,
            PipelineStageSnapshot definition,
            PipelineStageStatus status,
            String code,
            String message,
            String reason,
            String matrixValuesJson,
            Instant now) {
        return values.graphAggregate(run, definition, status, code, message, reason, matrixValuesJson, now);
    }

    Map<String, Object> graphParameters(PipelineRun run) {
        return values.graphParameters(run);
    }

    Map<String, Map<String, Object>> graphOutputs(List<PipelineStageRun> aggregates) {
        return values.graphOutputs(aggregates);
    }

    String graphConcurrencyKey(
            PipelineRun run, PipelineStageSnapshot definition, Map<String, Object> matrix, Map<String, Object> repeat) {
        return values.graphConcurrencyKey(run, definition, matrix, repeat);
    }

    boolean shouldRetryGraph(
            PipelineRun run,
            PipelineStageSnapshot definition,
            PipelineStageRun attempt,
            PipelineStageStatus status,
            String code) {
        return values.shouldRetryGraph(run, definition, attempt, status, code);
    }

    Duration retryDelay(PipelineStageSnapshot definition, int attempt) {
        return values.retryDelay(definition, attempt);
    }

    String evaluateGraphOutputs(PipelineRun run, PipelineStageSnapshot definition, PipelineStageRun attempt) {
        return values.evaluateGraphOutputs(run, definition, attempt);
    }

    boolean matchesOutputType(PipelineParameter.Type type, Object value) {
        return values.matchesOutputType(type, value);
    }
}
