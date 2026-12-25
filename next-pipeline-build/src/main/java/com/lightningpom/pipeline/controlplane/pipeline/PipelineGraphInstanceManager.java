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
import com.lightningpom.core.pipeline.PipelineStageKind;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineGraphPlanner;
import com.lightningpom.pipeline.core.pipeline.PipelineInstancePlan;
import com.lightningpom.pipeline.core.pipeline.PipelineInstancePlanner;
import com.lightningpom.pipeline.core.pipeline.PipelineInstanceSpec;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageExecution;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineStageStatus;
import com.lightningpom.pipeline.core.pipeline.PipelineStore;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import tools.jackson.databind.ObjectMapper;

/**
 * Manages v2 graph stage instance expansion (matrix, repeat/while loops, multi-agent script fan-out),
 * per-instance failure thresholds, retries, and rollup into the parent aggregate stage row. Owns the
 * collaborator wiring; row building, rollup aggregation and plan serialization live beside it.
 */
final class PipelineGraphInstanceManager implements GraphInstanceAdvancer.Support {

    interface Host {
        void driveRun(PipelineRun run);

        void createGraphTerminal(
                PipelineRun run,
                PipelineStageSnapshot definition,
                PipelineStageStatus status,
                String code,
                String message,
                String reason);

        PipelineStageRun graphAggregate(
                PipelineRun run,
                PipelineStageSnapshot definition,
                PipelineStageStatus status,
                String code,
                String message,
                String reason,
                String matrixValuesJson,
                Instant now);

        PipelineStageRun stageAttempt(
                PipelineRun run,
                PipelineStageSnapshot definition,
                String targetKey,
                Resolved resolved,
                int attempt,
                Instant now,
                PipelineStageExecution execution);

        Resolved resolveGraph(PipelineRun run, PipelineStageSnapshot definition, List<PipelineStageRun> existing);

        Map<String, Object> graphParameters(PipelineRun run);

        Set<String> ancestorKeys(PipelineDefinitionSnapshot snapshot, String stageKey);

        String graphConcurrencyKey(
                PipelineRun run,
                PipelineStageSnapshot definition,
                Map<String, Object> matrixValues,
                Map<String, Object> repeatValues);

        PipelineStageSnapshot definition(PipelineDefinitionSnapshot snapshot, String stageKey);

        boolean matchesOutputType(PipelineParameter.Type type, Object value);

        Map<String, Object> readJsonMap(String json);

        String writeJson(Object value);

        PipelineFeatures features();

        Duration expressionTimeout();
    }

    private final Host host;
    private final GraphInstanceAdvancer advancer;
    private final GraphInstanceRecords records;
    private final GraphInstanceRows rows;
    private final GraphInstanceRollup rollup;
    private final GraphInstanceExpansion expansion;

    PipelineGraphInstanceManager(
            PipelineStore store,
            UnitOfWork unitOfWork,
            Clock clock,
            ObjectMapper mapper,
            PipelineMetrics metrics,
            PipelineCancellationDispatcher cancellations,
            PipelineStagePlanner planner,
            Host host) {
        this.host = host;
        this.records = new GraphInstanceRecords(store, clock, mapper, host);
        this.rows = new GraphInstanceRows(store, unitOfWork, metrics, planner, host, records);
        this.rollup = new GraphInstanceRollup(store, store, clock, host, records, cancellations);
        this.expansion = new GraphInstanceExpansion(store, unitOfWork, metrics, mapper, host, records, rows);
        this.advancer = new GraphInstanceAdvancer(store, unitOfWork, this);
    }

    boolean isGraphInstanceStage(PipelineStageSnapshot definition) {
        return definition.orchestration().matrix() != null
                || definition.orchestration().repeat() != null
                || (definition.kind() == PipelineStageKind.SCRIPT
                        && definition.config().agentId() == null
                        && !definition.config().agentIds().isEmpty());
    }

    @Override
    public PipelineStageSnapshot definition(PipelineDefinitionSnapshot snapshot, String stageKey) {
        return host.definition(snapshot, stageKey);
    }

    @Override
    public Map<String, Object> readJsonMap(String json) {
        return host.readJsonMap(json);
    }

    @Override
    public Resolved resolveGraph(PipelineRun run, PipelineStageSnapshot definition, List<PipelineStageRun> existing) {
        return host.resolveGraph(run, definition, existing);
    }

    void createGraphInstanceStage(
            PipelineRun run,
            PipelineDefinitionSnapshot snapshot,
            PipelineGraphPlanner.Ready ready,
            List<PipelineStageRun> stageRuns,
            Instant now) {
        expansion.createGraphInstanceStage(run, snapshot, ready, stageRuns, now);
    }

    PipelineStageSnapshot instanceDefinition(PipelineStageSnapshot definition, PipelineStageRun attempt) {
        return records.instanceDefinition(definition, attempt.targetKey());
    }

    Map<String, Object> instanceMatrixValues(PipelineStageRun stage) {
        return rows.instanceMatrixValues(stage);
    }

    Map<String, Object> instanceRepeatValues(PipelineStageRun stage) {
        return rows.instanceRepeatValues(stage);
    }

    void rollupGraphInstances(
            PipelineRun run, PipelineDefinitionSnapshot snapshot, List<PipelineStageRun> rows, Instant now) {
        rollup.rollupGraphInstances(run, snapshot, rows, now);
    }

    boolean advanceGraphLoops(
            PipelineRun run, PipelineDefinitionSnapshot snapshot, List<PipelineStageRun> rows, Instant now) {
        return advancer.advanceGraphLoops(run, snapshot, rows, now);
    }

    boolean startDueGraphInstanceRetries(
            PipelineRun run, PipelineDefinitionSnapshot snapshot, List<PipelineStageRun> rows, Instant now) {
        return advancer.startDueGraphInstanceRetries(run, snapshot, rows, now);
    }

    void restartGraphInstanceStage(
            PipelineRun run,
            PipelineGraphPlanner.Ready ready,
            List<PipelineStageRun> aggregates,
            List<PipelineStageRun> rows,
            Instant now) {
        expansion.restartGraphInstanceStage(run, ready, aggregates, rows, now);
    }

    void rollupCancelledGraphInstances(
            PipelineRun run, PipelineDefinitionSnapshot snapshot, List<PipelineStageRun> rows) {
        rollup.rollupCancelledGraphInstances(run, snapshot, rows);
    }

    @Override
    public PipelineInstancePlanner.Environment instanceEnvironment(
            PipelineRun run, PipelineDefinitionSnapshot snapshot, PipelineStageSnapshot stage) {
        return records.instanceEnvironment(run, snapshot, stage);
    }

    @Override
    public PipelineStageSnapshot instanceDefinition(PipelineStageSnapshot definition, PipelineInstanceSpec spec) {
        return records.instanceDefinition(definition, spec);
    }

    @Override
    public PipelineStageRun graphInstanceAttempt(
            PipelineRun run,
            PipelineStageSnapshot definition,
            PipelineStageRun aggregate,
            PipelineInstanceSpec spec,
            Resolved resolved,
            int attempt,
            Instant now) {
        return rows.graphInstanceAttempt(run, definition, aggregate, spec, resolved, attempt, now);
    }

    @Override
    public void createGraphInstanceRows(
            PipelineRun run,
            PipelineStageRun parent,
            PipelineStageSnapshot definition,
            List<PipelineInstanceSpec> specs,
            Instant now) {
        rows.createGraphInstanceRows(run, parent, definition, specs, now);
    }

    @Override
    public void createSkippedGraphInstances(
            PipelineRun run,
            PipelineStageRun parent,
            PipelineStageSnapshot definition,
            List<PipelineInstanceSpec> specs,
            Instant now) {
        rows.createSkippedGraphInstances(run, parent, definition, specs, now);
    }

    @Override
    public List<PipelineStageRun> topLevelAggregates(List<PipelineStageRun> rows) {
        return records.topLevelAggregates(rows);
    }

    @Override
    public PipelineInstancePlan readInstancePlan(PipelineStageRun parent) {
        return records.readInstancePlan(parent);
    }

    @Override
    public String writeInstancePlan(PipelineInstancePlan plan) {
        return records.writeInstancePlan(plan);
    }
}
