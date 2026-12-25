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

import com.lightningpom.core.pipeline.PipelineDagDisabledException;
import com.lightningpom.core.pipeline.PipelineDependency;
import com.lightningpom.core.pipeline.PipelineFeatures;
import com.lightningpom.core.pipeline.PipelineParameter;
import com.lightningpom.core.pipeline.PipelineTriggerSource;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.UUID;

/** Per-stage simulation helpers: simulated rows, topological order, paths and instance counts. */
final class SimulationPlanningSupport {

    private SimulationPlanningSupport() {}

    static PipelineStageStatus status(
            PipelineSimulationRequest request, PipelineStageSnapshot definition, List<String> errors) {
        String requested = request.statuses().get(definition.stageKey());
        if (requested == null) {
            return PipelineStageStatus.SUCCEEDED;
        }
        try {
            PipelineStageStatus status = PipelineStageStatus.valueOf(requested);
            if (!status.isTerminal()) {
                throw new IllegalArgumentException("status is not terminal");
            }
            return status;
        } catch (IllegalArgumentException _) {
            errors.add(definition.stageKey() + ": invalid simulated status " + requested);
            return PipelineStageStatus.SUCCEEDED;
        }
    }

    static PipelineStageRun simulatedRow(
            PipelineStageSnapshot definition,
            PipelineStageStatus status,
            PipelineSimulationRequest request,
            Instant now,
            UUID runId) {
        String outputs = PipelineJson.writeValue(request.outputs().getOrDefault(definition.stageKey(), Map.of()));
        return new PipelineStageRun(
                UUID.randomUUID(),
                UUID.randomUUID(),
                runId,
                null,
                definition.stageKey(),
                0,
                "",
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
                status == PipelineStageStatus.FAILED ? "SIMULATED_FAILURE" : null,
                status == PipelineStageStatus.FAILED ? "simulated failure" : null,
                status == PipelineStageStatus.SKIPPED ? "SIMULATED" : null,
                null,
                null,
                null,
                null,
                null,
                now,
                status.isTerminal() ? now : null,
                now,
                now,
                PipelineStageExecution.aggregate(1, definition.orchestration().concurrencyKey()));
    }

    static List<String> topologicalOrder(List<PipelineStageSnapshot> stages) {
        Map<String, Integer> indegree = new HashMap<>();
        Map<String, List<String>> dependents = new HashMap<>();
        stages.forEach(stage -> {
            indegree.put(stage.stageKey(), stage.dependsOn().size());
            stage.dependsOn()
                    .forEach(dependency -> dependents
                            .computeIfAbsent(dependency.stageKey(), _ -> new ArrayList<>())
                            .add(stage.stageKey()));
        });
        PriorityQueue<String> ready = new PriorityQueue<>(Comparator.comparingInt(key -> stages.stream()
                .filter(stage -> stage.stageKey().equals(key))
                .findFirst()
                .orElseThrow()
                .positionIndex()));
        indegree.forEach((key, count) -> {
            if (count == 0) {
                ready.add(key);
            }
        });
        List<String> ordered = new ArrayList<>();
        while (!ready.isEmpty()) {
            String key = ready.remove();
            ordered.add(key);
            for (String dependent : dependents.getOrDefault(key, List.of())) {
                if (indegree.merge(dependent, -1, Integer::sum) == 0) {
                    ready.add(dependent);
                }
            }
        }
        if (ordered.size() != stages.size()) {
            return stages.stream().map(PipelineStageSnapshot::stageKey).toList();
        }
        return List.copyOf(ordered);
    }

    static List<String> criticalPath(List<PipelineStageSnapshot> stages, List<String> topological) {
        Map<String, PipelineStageSnapshot> byKey = new HashMap<>();
        stages.forEach(stage -> byKey.put(stage.stageKey(), stage));
        Map<String, List<String>> paths = new HashMap<>();
        Map<String, Long> weights = new HashMap<>();
        for (String key : topological) {
            PipelineStageSnapshot stage = byKey.get(key);
            List<String> best = List.of();
            long bestWeight = 0;
            for (PipelineDependency dependency : stage.dependsOn()) {
                List<String> candidate = paths.getOrDefault(dependency.stageKey(), List.of());
                long weight = weights.getOrDefault(dependency.stageKey(), 0L);
                if (weight > bestWeight) {
                    best = candidate;
                    bestWeight = weight;
                }
            }
            List<String> path = new ArrayList<>(best);
            path.add(key);
            paths.put(key, path);
            weights.put(key, bestWeight + stage.timeoutSeconds());
        }
        return weights.entrySet().stream()
                .max(Comparator.comparingLong(Map.Entry<String, Long>::getValue).thenComparing(Map.Entry::getKey))
                .map(Map.Entry::getKey)
                .map(paths::get)
                .orElseGet(List::of);
    }

    static Integer instanceCount(
            PipelineStageSnapshot stage,
            PipelineDefinitionSnapshot snapshot,
            PipelineSimulationRequest request,
            Instant now,
            ZoneId timezone,
            PipelineFeatures features,
            Duration timeout) {
        Map<String, PipelineStageSnapshot> definitions = new LinkedHashMap<>();
        snapshot.stages().forEach(definition -> definitions.put(definition.stageKey(), definition));
        Map<String, PipelineParameter> parameters = new LinkedHashMap<>();
        snapshot.options().parameters().forEach(parameter -> parameters.put(parameter.name(), parameter));
        Map<String, Integer> attempts = new HashMap<>();
        request.statuses().keySet().forEach(key -> attempts.put(key, 1));
        PipelineInstancePlanner.Environment environment = new PipelineInstancePlanner.Environment(
                parameters,
                request.parameters(),
                definitions,
                ancestors(definitions, stage.stageKey()),
                request.outputs(),
                request.statuses(),
                attempts,
                UUID.randomUUID(),
                PipelineTriggerSource.MANUAL,
                0,
                now,
                timezone,
                features,
                timeout);
        try {
            return PipelineInstancePlanner.initial(stage, environment)
                    .instances()
                    .size();
        } catch (PipelineDagDisabledException disabled) {
            return null;
        }
    }

    static Set<String> ancestors(Map<String, PipelineStageSnapshot> definitions, String stageKey) {
        Set<String> result = new HashSet<>();
        ArrayDeque<String> pending = new ArrayDeque<>();
        pending.add(stageKey);
        while (!pending.isEmpty()) {
            PipelineStageSnapshot stage = definitions.get(pending.remove());
            if (stage == null) {
                continue;
            }
            for (PipelineDependency dependency : stage.dependsOn()) {
                if (result.add(dependency.stageKey())) {
                    pending.add(dependency.stageKey());
                }
            }
        }
        return result;
    }

    static int matrixInstances(
            PipelineMatrix matrix,
            PipelineDefinitionSnapshot snapshot,
            PipelineSimulationRequest request,
            Instant now,
            ZoneId timezone,
            PipelineFeatures features,
            Duration timeout) {
        int count = 1;
        for (Object axis : matrix.axes().values()) {
            Object value = axis instanceof String expression
                    ? evaluate(expression, snapshot, request, now, timezone, features, timeout)
                    : axis;
            if (value instanceof List<?> list) {
                if (list.isEmpty()) {
                    count = 0;
                    break;
                }
                if (count > matrix.maxInstances() / list.size()) {
                    return matrix.maxInstances();
                }
                count *= list.size();
            }
        }
        return Math.min(matrix.maxInstances(), count + matrix.include().size());
    }

    static int loopInstances(
            PipelineRepeat repeat,
            PipelineDefinitionSnapshot snapshot,
            PipelineSimulationRequest request,
            Instant now,
            ZoneId timezone,
            PipelineFeatures features,
            Duration timeout) {
        if (repeat.mode() == PipelineRepeat.Mode.WHILE) {
            return repeat.maxIterations();
        }
        Object value = evaluate(repeat.items(), snapshot, request, now, timezone, features, timeout);
        return value instanceof List<?> list ? Math.min(repeat.maxIterations(), list.size()) : repeat.maxIterations();
    }

    static Object evaluate(
            String expression,
            PipelineDefinitionSnapshot snapshot,
            PipelineSimulationRequest request,
            Instant now,
            ZoneId timezone,
            PipelineFeatures features,
            Duration timeout) {
        Map<String, PipelineExpressionType> parameters = new HashMap<>();
        snapshot.options()
                .parameters()
                .forEach(parameter -> parameters.put(
                        parameter.name(),
                        switch (parameter.type()) {
                            case STRING -> PipelineExpressionType.STRING;
                            case NUMBER -> PipelineExpressionType.NUMBER;
                            case BOOLEAN -> PipelineExpressionType.BOOLEAN;
                            case JSON -> PipelineExpressionType.JSON;
                            case SECRET -> PipelineExpressionType.SECRET;
                        }));
        PipelineCompiledExpression compiled = PipelineExpressionCompiler.compile(
                expression, new PipelineExpressionScope(parameters, Map.of(), false, true));
        Map<String, Object> context = new HashMap<>();
        context.put("params", request.parameters());
        context.put("stages", Map.of());
        context.put("run", Map.of("id", "simulation", "trigger", "MANUAL", "chainDepth", 0));
        context.put("system", Map.of("now", now.toEpochMilli(), "timezone", timezone.getId()));
        context.put("repeat", Map.of());
        return PipelineExpressionEvaluator.evaluate(compiled, context, timeout);
    }
}
