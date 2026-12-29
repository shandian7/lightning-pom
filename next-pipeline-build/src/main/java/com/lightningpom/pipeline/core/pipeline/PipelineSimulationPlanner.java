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
        PlanContext ctx =
                new PlanContext(snapshot, request, now, timezone, features, expressionTimeout, UUID.randomUUID());
        Simulation simulation = new Simulation(ctx, ordered, definitions);
        simulation.runWaves();
        int[] instances = simulation.countInstances();
        return new Result(
                topological,
                simulation.waves,
                criticalPath,
                Map.copyOf(simulation.conditions),
                Map.copyOf(simulation.joins),
                simulation.peak,
                instances[0],
                instances[1],
                List.copyOf(simulation.warnings),
                List.copyOf(simulation.errors));
    }

    private record PlanContext(
            PipelineDefinitionSnapshot snapshot,
            PipelineSimulationRequest request,
            Instant now,
            ZoneId timezone,
            PipelineFeatures features,
            Duration expressionTimeout,
            UUID runId) {}

    private static final class Simulation {

        private final PlanContext ctx;
        private final List<PipelineStageSnapshot> ordered;
        private final Map<String, PipelineStageSnapshot> definitions;
        private final Map<String, PipelineStageRun> completed = new LinkedHashMap<>();
        private final Map<String, Map<String, Object>> outputs = new HashMap<>();
        private final List<List<String>> waves = new ArrayList<>();
        private final Map<String, String> conditions = new LinkedHashMap<>();
        private final Map<String, String> joins = new LinkedHashMap<>();
        private final Set<String> warnings = new LinkedHashSet<>();
        private final List<String> errors = new ArrayList<>();
        private int peak;

        private Simulation(
                PlanContext ctx, List<PipelineStageSnapshot> ordered, Map<String, PipelineStageSnapshot> definitions) {
            this.ctx = ctx;
            this.ordered = ordered;
            this.definitions = definitions;
        }

        private void runWaves() {
            for (int wave = 0; wave < MAX_WAVES; wave++) {
                PipelineGraphPlanner.Plan plan = PipelineGraphPlanner.plan(
                        ctx.snapshot(),
                        List.copyOf(completed.values()),
                        outputs,
                        ctx.request().parameters(),
                        ctx.runId(),
                        PipelineTriggerSource.MANUAL,
                        0,
                        ctx.now(),
                        ctx.timezone(),
                        ctx.features(),
                        ctx.expressionTimeout());
                applyDependencyActions(plan);
                applyFailures(plan);
                applySkips(plan);
                if (plan.ready().isEmpty()) {
                    if (completed.size() < ordered.size()) {
                        warnings.add(plan.stalled() ? "GRAPH_STALLED" : "GRAPH_WAITING");
                    }
                    return;
                }
                applyReady(plan.ready());
            }
        }

        private void applyDependencyActions(PipelineGraphPlanner.Plan plan) {
            for (PipelineGraphPlanner.DependencyAction action : plan.dependencyActions()) {
                PipelineStageStatus status =
                        action.cancel() ? PipelineStageStatus.CANCELLED : PipelineStageStatus.SKIPPED;
                completed.put(
                        action.definition().stageKey(),
                        SimulationPlanningSupport.simulatedRow(
                                action.definition(), status, ctx.request(), ctx.now(), ctx.runId()));
                warnings.add(action.definition().stageKey() + ": " + action.reason());
            }
        }

        private void applyFailures(PipelineGraphPlanner.Plan plan) {
            for (PipelineGraphPlanner.Failure failure : plan.failures()) {
                errors.add(failure.definition().stageKey() + ": " + failure.code() + " " + failure.message());
                completed.put(
                        failure.definition().stageKey(),
                        SimulationPlanningSupport.simulatedRow(
                                definitions.get(failure.definition().stageKey()),
                                PipelineStageStatus.FAILED,
                                ctx.request(),
                                ctx.now(),
                                ctx.runId()));
            }
        }

        private void applySkips(PipelineGraphPlanner.Plan plan) {
            for (PipelineGraphPlanner.Skip skip : plan.skipped()) {
                completed.put(
                        skip.definition().stageKey(),
                        SimulationPlanningSupport.simulatedRow(
                                definitions.get(skip.definition().stageKey()),
                                PipelineStageStatus.SKIPPED,
                                ctx.request(),
                                ctx.now(),
                                ctx.runId()));
                warnings.add(skip.definition().stageKey() + ": " + skip.reason());
            }
        }

        private void applyReady(List<PipelineGraphPlanner.Ready> readyStages) {
            List<String> readyKeys = readyStages.stream()
                    .map(ready -> ready.definition().stageKey())
                    .toList();
            waves.add(readyKeys);
            peak = Math.max(
                    peak, Math.min(readyKeys.size(), ctx.snapshot().options().maxParallelStages()));
            Set<String> concurrencyKeys = new HashSet<>();
            for (PipelineGraphPlanner.Ready ready : readyStages) {
                PipelineStageSnapshot definition = ready.definition();
                conditions.put(definition.stageKey(), ready.conditionResult());
                joins.put(definition.stageKey(), ready.joinResult());
                String key = definition.orchestration().concurrencyKey();
                if (key != null && !key.isBlank() && !concurrencyKeys.add(key)) {
                    warnings.add("CONCURRENCY_KEY_CONTENTION: " + key);
                }
                PipelineStageStatus status = SimulationPlanningSupport.status(ctx.request(), definition, errors);
                completed.put(
                        definition.stageKey(),
                        SimulationPlanningSupport.simulatedRow(
                                definition, status, ctx.request(), ctx.now(), ctx.runId()));
                outputs.put(
                        definition.stageKey(), ctx.request().outputs().getOrDefault(definition.stageKey(), Map.of()));
                if (status == PipelineStageStatus.FAILED) {
                    warnings.add("SIMULATED_FAILURE: " + definition.stageKey());
                }
            }
        }

        private int[] countInstances() {
            int matrixInstances = 0;
            int loopInstances = 0;
            for (PipelineStageSnapshot stage : ordered) {
                int[] counted = countStageInstances(stage);
                matrixInstances += counted[0];
                loopInstances += counted[1];
            }
            return new int[] {matrixInstances, loopInstances};
        }

        private int[] countStageInstances(PipelineStageSnapshot stage) {
            Integer direct = directInstanceCount(stage);
            if (direct != null) {
                return new int[] {
                    stage.orchestration().matrix() == null ? 0 : direct,
                    stage.orchestration().repeat() == null ? 0 : direct
                };
            }
            return countCapabilityInstances(stage);
        }

        private Integer directInstanceCount(PipelineStageSnapshot stage) {
            PipelineMatrix matrix = stage.orchestration().matrix();
            PipelineRepeat repeat = stage.orchestration().repeat();
            boolean fanout = stage.kind() == PipelineStageKind.SCRIPT
                    && stage.config().agentId() == null
                    && !stage.config().agentIds().isEmpty();
            if (matrix == null && repeat == null && !fanout) {
                return null;
            }
            return SimulationPlanningSupport.instanceCount(
                    stage,
                    ctx.snapshot(),
                    ctx.request(),
                    ctx.now(),
                    ctx.timezone(),
                    ctx.features(),
                    ctx.expressionTimeout());
        }

        private int[] countCapabilityInstances(PipelineStageSnapshot stage) {
            PipelineMatrix matrix = stage.orchestration().matrix();
            PipelineRepeat repeat = stage.orchestration().repeat();
            int matrixInstances = 0;
            int loopInstances = 0;
            if (matrix != null) {
                matrixInstances = SimulationPlanningSupport.matrixInstances(
                        matrix,
                        ctx.snapshot(),
                        ctx.request(),
                        ctx.now(),
                        ctx.timezone(),
                        ctx.features(),
                        ctx.expressionTimeout());
                if (!ctx.features().matrix()) {
                    warnings.add("CAPABILITY_DISABLED: matrix:" + stage.stageKey());
                }
            }
            if (repeat != null) {
                loopInstances = SimulationPlanningSupport.loopInstances(
                        repeat,
                        ctx.snapshot(),
                        ctx.request(),
                        ctx.now(),
                        ctx.timezone(),
                        ctx.features(),
                        ctx.expressionTimeout());
                if (!ctx.features().loops()) {
                    warnings.add("CAPABILITY_DISABLED: repeat:" + stage.stageKey());
                }
            }
            if (stage.orchestration().pipeline() != null && !ctx.features().subpipelines()) {
                warnings.add("CAPABILITY_DISABLED: subpipeline:" + stage.stageKey());
            }
            return new int[] {matrixInstances, loopInstances};
        }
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
