package com.lightningpom.core.pipeline;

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
        List<String> topological = topologicalOrder(ordered);
        List<String> criticalPath = criticalPath(ordered, topological);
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
                        action.definition().stageKey(), simulatedRow(action.definition(), status, request, now, runId));
                warnings.add(action.definition().stageKey() + ": " + action.reason());
            }
            for (PipelineGraphPlanner.Failure failure : plan.failures()) {
                errors.add(failure.definition().stageKey() + ": " + failure.code() + " " + failure.message());
                completed.put(
                        failure.definition().stageKey(),
                        simulatedRow(
                                definitions.get(failure.definition().stageKey()),
                                PipelineStageStatus.FAILED,
                                request,
                                now,
                                runId));
            }
            for (PipelineGraphPlanner.Skip skip : plan.skipped()) {
                completed.put(
                        skip.definition().stageKey(),
                        simulatedRow(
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
                PipelineStageStatus status = status(request, definition, errors);
                completed.put(definition.stageKey(), simulatedRow(definition, status, request, now, runId));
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
                Integer instances = instanceCount(stage, snapshot, request, now, timezone, features, expressionTimeout);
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
                matrixInstances +=
                        matrixInstances(matrix, snapshot, request, now, timezone, features, expressionTimeout);
                if (!features.matrix()) {
                    warnings.add("CAPABILITY_DISABLED: matrix:" + stage.stageKey());
                }
            }
            if (repeat != null) {
                loopInstances += loopInstances(repeat, snapshot, request, now, timezone, features, expressionTimeout);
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

    private static PipelineStageStatus status(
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
        } catch (IllegalArgumentException invalid) {
            errors.add(definition.stageKey() + ": invalid simulated status " + requested);
            return PipelineStageStatus.SUCCEEDED;
        }
    }

    private static PipelineStageRun simulatedRow(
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

    private static List<String> topologicalOrder(List<PipelineStageSnapshot> stages) {
        Map<String, Integer> indegree = new HashMap<>();
        Map<String, List<String>> dependents = new HashMap<>();
        stages.forEach(stage -> {
            indegree.put(stage.stageKey(), stage.dependsOn().size());
            stage.dependsOn()
                    .forEach(dependency -> dependents
                            .computeIfAbsent(dependency.stageKey(), ignored -> new ArrayList<>())
                            .add(stage.stageKey()));
        });
        java.util.PriorityQueue<String> ready =
                new java.util.PriorityQueue<>(Comparator.comparingInt(key -> stages.stream()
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

    private static List<String> criticalPath(List<PipelineStageSnapshot> stages, List<String> topological) {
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

    private static Integer instanceCount(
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

    private static Set<String> ancestors(Map<String, PipelineStageSnapshot> definitions, String stageKey) {
        Set<String> result = new HashSet<>();
        java.util.ArrayDeque<String> pending = new java.util.ArrayDeque<>();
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

    private static int matrixInstances(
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

    private static int loopInstances(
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

    private static Object evaluate(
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
