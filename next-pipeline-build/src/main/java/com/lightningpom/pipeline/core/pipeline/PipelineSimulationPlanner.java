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
package com.lightningpom.pipeline.core.pipeline;

import com.lightningpom.core.pipeline.PipelineFeatures;
import com.lightningpom.core.pipeline.PipelineStageKind;
import com.lightningpom.core.pipeline.PipelineTriggerSource;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Predicts graph waves and terminal outcomes without creating runs or invoking stage gateways. */
public final class PipelineSimulationPlanner {

    private static final int MAX_WAVES = 1000;

    private PipelineSimulationPlanner() {}

    public static Result plan(
            PipelineDefinitionSnapshot snapshot,
            PipelineSimulationRequest request,
            Instant now,
            ZoneId timezone,
            PipelineFeatures features,
            Duration expressionTimeout) {
        List<PipelineStageSnapshot> ordered = snapshot.stages().stream()
                .sorted(Comparator.comparingInt(PipelineStageSnapshot::positionIndex))
                .toList();
        Map<String, PipelineStageSnapshot> definitions = new LinkedHashMap<>();
        ordered.forEach(stage -> definitions.put(stage.stageKey(), stage));
        List<String> topological = SimulationPlanningSupport.topologicalOrder(ordered);
        List<String> criticalPath = SimulationPlanningSupport.criticalPath(ordered, topological);
        Map<String, PipelineStageRun> completed = new LinkedHashMap<>();
        Map<String, Map<String, Object>> outputs = new HashMap<>();
        List<List<String>> waves = new ArrayList<>();
        Map<String, String> conditions = new LinkedHashMap<>();
        Map<String, String> joins = new LinkedHashMap<>();
        Set<String> warnings = new LinkedHashSet<>();
        List<String> errors = new ArrayList<>();
        int peak = 0;
        UUID runId = UUID.randomUUID();

        for (int wave = 0; wave < MAX_WAVES; wave++) {
            PipelineGraphPlanner.Plan plan = PipelineGraphPlanner.plan(
                    snapshot,
                    List.copyOf(completed.values()),
                    outputs,
                    request.parameters(),
                    runId,
                    PipelineTriggerSource.MANUAL,
                    0,
                    now,
                    timezone,
                    features,
                    expressionTimeout);
            for (PipelineGraphPlanner.DependencyAction action : plan.dependencyActions()) {
                PipelineStageStatus status =
                        action.cancel() ? PipelineStageStatus.CANCELLED : PipelineStageStatus.SKIPPED;
                completed.put(
                        action.definition().stageKey(),
                        SimulationPlanningSupport.simulatedRow(action.definition(), status, request, now, runId));
                warnings.add(action.definition().stageKey() + ": " + action.reason());
            }
            for (PipelineGraphPlanner.Failure failure : plan.failures()) {
                errors.add(failure.definition().stageKey() + ": " + failure.code() + " " + failure.message());
                completed.put(
                        failure.definition().stageKey(),
                        SimulationPlanningSupport.simulatedRow(
                                definitions.get(failure.definition().stageKey()),
                                PipelineStageStatus.FAILED,
                                request,
                                now,
                                runId));
            }
            for (PipelineGraphPlanner.Skip skip : plan.skipped()) {
                completed.put(
                        skip.definition().stageKey(),
                        SimulationPlanningSupport.simulatedRow(
                                definitions.get(skip.definition().stageKey()),
                                PipelineStageStatus.SKIPPED,
                                request,
                                now,
                                runId));
                warnings.add(skip.definition().stageKey() + ": " + skip.reason());
            }
            if (plan.ready().isEmpty()) {
                if (completed.size() < ordered.size()) {
                    warnings.add(plan.stalled() ? "GRAPH_STALLED" : "GRAPH_WAITING");
                }
                break;
            }
            List<String> readyKeys = plan.ready().stream()
                    .map(ready -> ready.definition().stageKey())
                    .toList();
            waves.add(readyKeys);
            peak = Math.max(peak, Math.min(readyKeys.size(), snapshot.options().maxParallelStages()));
            Set<String> concurrencyKeys = new HashSet<>();
            for (PipelineGraphPlanner.Ready ready : plan.ready()) {
                PipelineStageSnapshot definition = ready.definition();
                conditions.put(definition.stageKey(), ready.conditionResult());
                joins.put(definition.stageKey(), ready.joinResult());
                String key = definition.orchestration().concurrencyKey();
                if (key != null && !key.isBlank() && !concurrencyKeys.add(key)) {
                    warnings.add("CONCURRENCY_KEY_CONTENTION: " + key);
                }
                PipelineStageStatus status = SimulationPlanningSupport.status(request, definition, errors);
                completed.put(
                        definition.stageKey(),
                        SimulationPlanningSupport.simulatedRow(definition, status, request, now, runId));
                Map<String, Object> stageOutputs = request.outputs().getOrDefault(definition.stageKey(), Map.of());
                outputs.put(definition.stageKey(), stageOutputs);
                if (status == PipelineStageStatus.FAILED) {
                    warnings.add("SIMULATED_FAILURE: " + definition.stageKey());
                }
            }
        }
        int matrixInstances = 0;
        int loopInstances = 0;
        for (PipelineStageSnapshot stage : ordered) {
            PipelineMatrix matrix = stage.orchestration().matrix();
            PipelineRepeat repeat = stage.orchestration().repeat();
            boolean fanout = stage.kind() == PipelineStageKind.SCRIPT
                    && stage.config().agentId() == null
                    && !stage.config().agentIds().isEmpty();
            if (matrix != null || repeat != null || fanout) {
                Integer instances = SimulationPlanningSupport.instanceCount(
                        stage, snapshot, request, now, timezone, features, expressionTimeout);
                if (instances != null) {
                    if (matrix != null) {
                        matrixInstances += instances;
                    }
                    if (repeat != null) {
                        loopInstances += instances;
                    }
                    continue;
                }
            }
            if (matrix != null) {
                matrixInstances += SimulationPlanningSupport.matrixInstances(
                        matrix, snapshot, request, now, timezone, features, expressionTimeout);
                if (!features.matrix()) {
                    warnings.add("CAPABILITY_DISABLED: matrix:" + stage.stageKey());
                }
            }
            if (repeat != null) {
                loopInstances += SimulationPlanningSupport.loopInstances(
                        repeat, snapshot, request, now, timezone, features, expressionTimeout);
                if (!features.loops()) {
                    warnings.add("CAPABILITY_DISABLED: repeat:" + stage.stageKey());
                }
            }
            if (stage.orchestration().pipeline() != null && !features.subpipelines()) {
                warnings.add("CAPABILITY_DISABLED: subpipeline:" + stage.stageKey());
            }
        }
        return new Result(
                topological,
                waves,
                criticalPath,
                Map.copyOf(conditions),
                Map.copyOf(joins),
                peak,
                matrixInstances,
                loopInstances,
                List.copyOf(warnings),
                List.copyOf(errors));
    }

    public record Result(
            List<String> topologicalOrder,
            List<List<String>> readyWaves,
            List<String> criticalPath,
            Map<String, String> conditionResults,
            Map<String, String> joinResults,
            int expectedConcurrencyPeak,
            int matrixInstances,
            int loopInstances,
            List<String> warnings,
            List<String> errors) {}
}
