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

import com.lightningpom.core.pipeline.PipelineDagDisabledException;
import com.lightningpom.core.pipeline.PipelineLimitExceededException;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.pipeline.core.pipeline.PipelineConditionInvalidException;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineGraphPlanner;
import com.lightningpom.pipeline.core.pipeline.PipelineInstancePlan;
import com.lightningpom.pipeline.core.pipeline.PipelineInstancePlanner;
import com.lightningpom.pipeline.core.pipeline.PipelineInstanceSpec;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRowRole;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineStageStatus;
import com.lightningpom.pipeline.core.pipeline.PipelineStageStore;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/** Creates the instance plan's rows on first start and restarts the same instances on retry. */
final class GraphInstanceExpansion {

    private final PipelineStageStore stageStore;
    private final UnitOfWork unitOfWork;
    private final PipelineMetrics metrics;
    private final ObjectMapper mapper;
    private final PipelineGraphInstanceManager.Host host;
    private final GraphInstanceRecords records;
    private final GraphInstanceRows rows;

    GraphInstanceExpansion(
            PipelineStageStore stageStore,
            UnitOfWork unitOfWork,
            PipelineMetrics metrics,
            ObjectMapper mapper,
            PipelineGraphInstanceManager.Host host,
            GraphInstanceRecords records,
            GraphInstanceRows rows) {
        this.stageStore = stageStore;
        this.unitOfWork = unitOfWork;
        this.metrics = metrics;
        this.mapper = mapper;
        this.host = host;
        this.records = records;
        this.rows = rows;
    }

    void createGraphInstanceStage(
            PipelineRun run,
            PipelineDefinitionSnapshot snapshot,
            PipelineGraphPlanner.Ready ready,
            List<PipelineStageRun> stageRuns,
            Instant now) {
        PipelineStageSnapshot definition = ready.definition();
        PipelineInstancePlan plan;
        try {
            plan = PipelineInstancePlanner.initial(definition, records.instanceEnvironment(run, snapshot, definition));
        } catch (PipelineLimitExceededException failure) {
            host.createGraphTerminal(
                    run,
                    definition,
                    PipelineStageStatus.FAILED,
                    "PIPELINE_LIMIT_EXCEEDED",
                    PipelineExecutor.bounded(failure.getMessage()),
                    null);
            host.driveRun(run);
            return;
        } catch (PipelineConditionInvalidException | PipelineDagDisabledException failure) {
            metrics.expressionError();
            host.createGraphTerminal(
                    run,
                    definition,
                    PipelineStageStatus.FAILED,
                    "EXPRESSION_ERROR",
                    PipelineExecutor.bounded(failure.getMessage()),
                    null);
            host.driveRun(run);
            return;
        }
        long existingInstances = stageRuns.stream()
                .filter(stage -> stage.rowRole() == PipelineStageRowRole.AGGREGATE
                        && stage.execution().parentStageRunId() != null)
                .count();
        if (existingInstances + plan.instances().size() > 500) {
            host.createGraphTerminal(
                    run,
                    definition,
                    PipelineStageStatus.FAILED,
                    "PIPELINE_LIMIT_EXCEEDED",
                    "run instance expansion exceeds 500",
                    null);
            host.driveRun(run);
            return;
        }
        metrics.matrixInstances(definition.stageKey(), plan.instances().size());
        String planJson;
        try {
            planJson = mapper.writeValueAsString(plan);
        } catch (JacksonException failure) {
            throw new IllegalStateException("instance plan cannot be serialized", failure);
        }
        PipelineStageRun parent =
                host.graphAggregate(run, definition, PipelineStageStatus.QUEUED, null, null, null, planJson, now);
        List<PipelineStageRun> aggregates = stageRuns.stream()
                .filter(stage -> stage.rowRole() == PipelineStageRowRole.AGGREGATE
                        && stage.execution().parentStageRunId() == null)
                .toList();
        List<PipelineStageRun> createdAggregates = new ArrayList<>();
        List<PipelineStageRun> createdAttempts = new ArrayList<>();
        for (PipelineInstanceSpec spec : plan.instances()) {
            PipelineStageSnapshot instanceDefinition = records.instanceDefinition(definition, spec);
            Resolved resolved;
            try {
                resolved = host.resolveGraph(run, instanceDefinition, aggregates);
            } catch (PipelineExecutor.ReferenceGoneException failure) {
                PipelineStageRun failed = rows.graphInstanceAggregate(
                        run,
                        instanceDefinition,
                        parent,
                        spec,
                        PipelineStageStatus.FAILED,
                        "REFERENCE_GONE",
                        PipelineExecutor.bounded(failure.getMessage()),
                        null,
                        now);
                createdAggregates.add(failed);
                continue;
            }
            PipelineStageRun aggregate = rows.graphInstanceAggregate(
                    run, instanceDefinition, parent, spec, PipelineStageStatus.QUEUED, null, null, null, now);
            PipelineStageRun attempt =
                    rows.graphInstanceAttempt(run, instanceDefinition, aggregate, spec, resolved, 1, now);
            createdAggregates.add(aggregate);
            createdAttempts.add(attempt);
        }
        unitOfWork.run(() -> {
            stageStore.createStage(parent, run.fencingToken());
            stageStore.setStageGraphState(
                    run.tenantId(), parent.id(), ready.conditionResult(), ready.joinResult(), now);
            for (PipelineStageRun aggregate : createdAggregates) {
                stageStore.createStage(aggregate, run.fencingToken());
            }
            for (PipelineStageRun attempt : createdAttempts) {
                stageStore.createStage(attempt, run.fencingToken());
            }
        });
        host.driveRun(run);
    }

    void restartGraphInstanceStage(
            PipelineRun run,
            PipelineGraphPlanner.Ready ready,
            List<PipelineStageRun> aggregates,
            List<PipelineStageRun> rows,
            Instant now) {
        PipelineStageRun parent = aggregates.stream()
                .filter(stage -> stage.stageKey().equals(ready.definition().stageKey()))
                .findFirst()
                .orElseThrow();
        PipelineInstancePlan plan = records.readInstancePlan(parent);
        List<PipelineStageRun> attempts = new ArrayList<>();
        Map<UUID, Integer> attemptNumbers = new HashMap<>();
        for (PipelineInstanceSpec spec : plan.instances()) {
            PipelineStageRun aggregate = rows.stream()
                    .filter(stage -> stage.rowRole() == PipelineStageRowRole.AGGREGATE
                            && parent.id().equals(stage.execution().parentStageRunId())
                            && spec.instanceKey().equals(stage.execution().instanceKey()))
                    .findFirst()
                    .orElse(null);
            if (aggregate == null) {
                continue;
            }
            PipelineStageSnapshot definition = records.instanceDefinition(ready.definition(), spec);
            Resolved resolved;
            try {
                resolved = host.resolveGraph(run, definition, aggregates);
            } catch (PipelineExecutor.ReferenceGoneException failure) {
                stageStore.updateStageAggregate(
                        run.tenantId(),
                        aggregate.id(),
                        PipelineStageStatus.FAILED,
                        "REFERENCE_GONE",
                        PipelineExecutor.bounded(failure.getMessage()),
                        null,
                        aggregate.currentAttempt() + 1,
                        null,
                        "REFERENCE_GONE",
                        "{}",
                        now,
                        now);
                continue;
            }
            int attempt = aggregate.currentAttempt() + 1;
            attempts.add(this.rows.graphInstanceAttempt(run, definition, aggregate, spec, resolved, attempt, now));
            attemptNumbers.put(aggregate.id(), attempt);
        }
        unitOfWork.run(() -> {
            for (PipelineStageRun attempt : attempts) {
                stageStore.createStage(attempt, run.fencingToken());
                stageStore.updateStageAggregate(
                        run.tenantId(),
                        attempt.aggregateStageRunId(),
                        PipelineStageStatus.QUEUED,
                        null,
                        null,
                        null,
                        attemptNumbers.get(attempt.aggregateStageRunId()),
                        null,
                        null,
                        "{}",
                        null,
                        now);
            }
            stageStore.updateStageAggregate(
                    run.tenantId(),
                    parent.id(),
                    PipelineStageStatus.RUNNING,
                    null,
                    null,
                    null,
                    ready.attempt(),
                    null,
                    null,
                    "{}",
                    null,
                    now);
            stageStore.setStageInstancePlan(
                    run.tenantId(),
                    parent.id(),
                    records.writeInstancePlan(new PipelineInstancePlan(plan.bases(), plan.instances(), false)),
                    now);
        });
        host.driveRun(run);
    }
}
