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

import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.pipeline.core.pipeline.PipelineInstanceSpec;
import com.lightningpom.pipeline.core.pipeline.PipelineJson;
import com.lightningpom.pipeline.core.pipeline.PipelineQueueState;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageExecution;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRowRole;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineStageStatus;
import com.lightningpom.pipeline.core.pipeline.PipelineStageStore;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Builds and persists aggregate/attempt rows for one instance of a matrix, repeat or multi-agent stage. */
final class GraphInstanceRows {

    private final PipelineStageStore stageStore;
    private final UnitOfWork unitOfWork;
    private final PipelineMetrics metrics;
    private final PipelineStagePlanner planner;
    private final PipelineGraphInstanceManager.Host host;
    private final GraphInstanceRecords records;

    GraphInstanceRows(
            PipelineStageStore stageStore,
            UnitOfWork unitOfWork,
            PipelineMetrics metrics,
            PipelineStagePlanner planner,
            PipelineGraphInstanceManager.Host host,
            GraphInstanceRecords records) {
        this.stageStore = stageStore;
        this.unitOfWork = unitOfWork;
        this.metrics = metrics;
        this.planner = planner;
        this.host = host;
        this.records = records;
    }

    PipelineStageRun graphInstanceAggregate(
            PipelineRun run,
            PipelineStageSnapshot definition,
            PipelineStageRun parent,
            PipelineInstanceSpec spec,
            PipelineStageStatus status,
            String code,
            String message,
            String reason,
            Instant now) {
        PipelineStageExecution execution = new PipelineStageExecution(
                spec.instanceKey(),
                spec.instanceIndex(),
                records.instanceValuesJson(spec),
                definition.orchestration().retry() == null
                        ? 1
                        : definition.orchestration().retry().maxAttempts(),
                1,
                null,
                null,
                PipelineStageRowRole.AGGREGATE,
                null,
                parent.id(),
                null,
                null,
                null,
                "{}",
                host.graphConcurrencyKey(run, definition, spec.matrixValues(), records.repeatValues(spec)),
                PipelineQueueState.WAITING,
                run.execution().priority(),
                now,
                now.plusSeconds(planner.queueTtlSeconds(run)),
                null,
                null);
        return new PipelineStageRun(
                UUID.randomUUID(),
                run.tenantId(),
                run.id(),
                null,
                definition.stageKey(),
                0,
                spec.targetKey(),
                null,
                null,
                status,
                definition.configVersion(),
                PipelineJson.writeConfig(definition.config()),
                "{}",
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                1,
                0,
                0,
                false,
                0,
                code,
                message,
                reason,
                null,
                null,
                null,
                null,
                null,
                null,
                status.isTerminal() ? now : null,
                now,
                now,
                execution);
    }

    public PipelineStageRun graphInstanceAttempt(
            PipelineRun run,
            PipelineStageSnapshot definition,
            PipelineStageRun aggregate,
            PipelineInstanceSpec spec,
            Resolved resolved,
            int attempt,
            Instant now) {
        PipelineStageExecution execution = new PipelineStageExecution(
                spec.instanceKey(),
                spec.instanceIndex(),
                records.instanceValuesJson(spec),
                aggregate.execution().maxAttempts(),
                attempt,
                null,
                null,
                PipelineStageRowRole.ATTEMPT,
                aggregate.id(),
                aggregate.execution().parentStageRunId(),
                null,
                null,
                null,
                "{}",
                host.graphConcurrencyKey(run, definition, spec.matrixValues(), records.repeatValues(spec)),
                PipelineQueueState.WAITING,
                run.execution().priority(),
                now,
                now.plusSeconds(planner.queueTtlSeconds(run)),
                null,
                null);
        return host.stageAttempt(run, definition, spec.targetKey(), resolved, attempt, now, execution);
    }

    public void createGraphInstanceRows(
            PipelineRun run,
            PipelineStageRun parent,
            PipelineStageSnapshot definition,
            List<PipelineInstanceSpec> specs,
            Instant now) {
        List<PipelineStageRun> aggregates = new ArrayList<>();
        List<PipelineStageRun> attempts = new ArrayList<>();
        for (PipelineInstanceSpec spec : specs) {
            PipelineStageSnapshot instanceDefinition = records.instanceDefinition(definition, spec);
            Resolved resolved;
            try {
                resolved = host.resolveGraph(
                        run,
                        instanceDefinition,
                        records.topLevelAggregates(stageStore.stages(run.tenantId(), run.id())));
            } catch (PipelineExecutor.ReferenceGoneException failure) {
                aggregates.add(graphInstanceAggregate(
                        run,
                        instanceDefinition,
                        parent,
                        spec,
                        PipelineStageStatus.FAILED,
                        "REFERENCE_GONE",
                        PipelineExecutor.bounded(failure.getMessage()),
                        null,
                        now));
                continue;
            }
            PipelineStageRun aggregate = graphInstanceAggregate(
                    run, instanceDefinition, parent, spec, PipelineStageStatus.QUEUED, null, null, null, now);
            aggregates.add(aggregate);
            attempts.add(graphInstanceAttempt(run, instanceDefinition, aggregate, spec, resolved, 1, now));
        }
        unitOfWork.run(() -> {
            for (PipelineStageRun aggregate : aggregates) {
                stageStore.createStage(aggregate, run.fencingToken());
            }
            for (PipelineStageRun attempt : attempts) {
                stageStore.createStage(attempt, run.fencingToken());
            }
        });
        if (definition.orchestration().repeat() != null) {
            for (int index = 0; index < specs.size(); index++) {
                metrics.loopIteration(definition.stageKey());
            }
        }
    }

    public void createSkippedGraphInstances(
            PipelineRun run,
            PipelineStageRun parent,
            PipelineStageSnapshot definition,
            List<PipelineInstanceSpec> specs,
            Instant now) {
        unitOfWork.run(() -> {
            for (PipelineInstanceSpec spec : specs) {
                stageStore.createStage(
                        graphInstanceAggregate(
                                run,
                                definition,
                                parent,
                                spec,
                                PipelineStageStatus.SKIPPED,
                                null,
                                null,
                                "LOOP_NOT_RUN",
                                now),
                        run.fencingToken());
            }
        });
    }

    Map<String, Object> instanceMatrixValues(PipelineStageRun stage) {
        Object values = host.readJsonMap(stage.execution().matrixValuesJson()).get("matrix");
        if (!(values instanceof Map<?, ?> map)) {
            return Map.of();
        }
        Map<String, Object> result = new LinkedHashMap<>();
        map.forEach((key, value) -> result.put(String.valueOf(key), value));
        return result;
    }

    Map<String, Object> instanceRepeatValues(PipelineStageRun stage) {
        Map<String, Object> values = host.readJsonMap(stage.execution().matrixValuesJson());
        Map<String, Object> repeat = new LinkedHashMap<>();
        repeat.put("index", values.getOrDefault("repeatIndex", 0));
        repeat.put("item", values.get("repeatItem"));
        repeat.put("outputs", List.of());
        return repeat;
    }
}
