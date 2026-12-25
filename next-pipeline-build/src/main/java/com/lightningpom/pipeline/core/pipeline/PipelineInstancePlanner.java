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
import com.lightningpom.core.pipeline.PipelineFeatures;
import com.lightningpom.core.pipeline.PipelineLimitExceededException;
import com.lightningpom.core.pipeline.PipelineParameter;
import com.lightningpom.core.pipeline.PipelineStageKind;
import com.lightningpom.core.pipeline.PipelineTriggerSource;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** Pure, bounded matrix/repeat expansion with stable instance identities. */
public final class PipelineInstancePlanner {

    private static final int MAX_STAGE_INSTANCES = 100;

    private PipelineInstancePlanner() {}

    public static PipelineInstancePlan initial(PipelineStageSnapshot stage, Environment environment) {
        requireCapabilities(stage, environment.features());
        List<Map<String, Object>> matrix = matrixValues(stage, environment);
        List<PipelineInstanceSpec> bases = bases(stage, matrix);
        List<PipelineInstanceSpec> instances = new ArrayList<>();
        PipelineRepeat repeat = stage.orchestration().repeat();
        if (repeat == null) {
            for (int index = 0; index < bases.size(); index++) {
                instances.add(withIndices(bases.get(index), index, 0, null));
            }
        } else if (repeat.mode() == PipelineRepeat.Mode.FOR_EACH) {
            for (PipelineInstanceSpec base : bases) {
                List<Object> items = items(stage, repeat, environment, base.matrixValues());
                int limit = Math.min(repeat.maxIterations(), items.size());
                for (int index = 0; index < limit; index++) {
                    instances.add(withIndices(base, instances.size(), index, items.get(index)));
                }
            }
        } else {
            for (PipelineInstanceSpec base : bases) {
                Map<String, Object> repeatContext = repeatContext(0, null, List.of());
                if (booleanExpression(stage.orchestration().repeat().when(), stage, environment, base, repeatContext)) {
                    instances.add(withIndices(base, instances.size(), 0, null));
                }
            }
        }
        if (instances.size() > MAX_STAGE_INSTANCES) {
            throw new PipelineLimitExceededException("stage instance expansion exceeds 100");
        }
        return new PipelineInstancePlan(bases, List.copyOf(instances));
    }

    public static Optional<PipelineInstanceSpec> nextWhile(
            PipelineStageSnapshot stage,
            PipelineInstancePlan plan,
            List<PipelineInstanceSpec> existing,
            Map<String, Map<String, Object>> outputs,
            int nextInstanceIndex,
            Environment environment) {
        PipelineRepeat repeat = stage.orchestration().repeat();
        if (repeat == null || repeat.mode() != PipelineRepeat.Mode.WHILE || plan.complete()) {
            return Optional.empty();
        }
        requireCapabilities(stage, environment.features());
        Map<String, List<PipelineInstanceSpec>> byBase = new HashMap<>();
        for (PipelineInstanceSpec spec : existing) {
            byBase.computeIfAbsent(spec.baseKey(), _ -> new ArrayList<>()).add(spec);
        }
        for (PipelineInstanceSpec base : plan.bases()) {
            List<PipelineInstanceSpec> iterations = byBase.getOrDefault(base.baseKey(), List.of()).stream()
                    .sorted(Comparator.comparingInt(PipelineInstanceSpec::repeatIndex))
                    .toList();
            if (iterations.isEmpty()) {
                continue;
            }
            PipelineInstanceSpec latest = iterations.getLast();
            List<Map<String, Object>> priorOutputs = iterations.stream()
                    .map(spec -> outputs.getOrDefault(spec.instanceKey(), Map.of()))
                    .toList();
            Map<String, Object> completed = new LinkedHashMap<>();
            completed.put("index", latest.repeatIndex());
            completed.put("item", latest.repeatItem());
            completed.put("outputs", priorOutputs);
            if (repeat.breakWhen() != null
                    && booleanExpression(repeat.breakWhen(), stage, environment, latest, completed)) {
                continue;
            }
            int nextIndex = latest.repeatIndex() + 1;
            if (nextIndex >= repeat.maxIterations()) {
                continue;
            }
            Map<String, Object> next = new LinkedHashMap<>();
            next.put("index", nextIndex);
            next.put("item", null);
            next.put("outputs", priorOutputs);
            if (booleanExpression(repeat.when(), stage, environment, latest, next)) {
                return Optional.of(withIndices(base, nextInstanceIndex, nextIndex, null));
            }
        }
        return Optional.empty();
    }

    public static PipelineInstanceSpec skipped(
            PipelineInstanceSpec base, int instanceIndex, int repeatIndex, Object item) {
        return withIndices(base, instanceIndex, repeatIndex, item);
    }

    private static void requireCapabilities(PipelineStageSnapshot stage, PipelineFeatures features) {
        if (stage.orchestration().matrix() != null && !features.matrix()) {
            throw new PipelineDagDisabledException("pipeline matrices are disabled");
        }
        if (stage.orchestration().repeat() != null && !features.loops()) {
            throw new PipelineDagDisabledException("pipeline loops are disabled");
        }
    }

    private static List<Map<String, Object>> matrixValues(PipelineStageSnapshot stage, Environment environment) {
        PipelineMatrix matrix = stage.orchestration().matrix();
        if (matrix == null) {
            return List.of(Map.of());
        }
        List<Map<String, Object>> values = new ArrayList<>();
        values.add(Map.of());
        for (Map.Entry<String, Object> axis : matrix.axes().entrySet()) {
            Object raw = axis.getValue() instanceof String expression
                    ? evaluate(expression, stage, environment, Map.of(), Map.of())
                    : axis.getValue();
            if (!(raw instanceof List<?> list)) {
                throw new PipelineConditionInvalidException("matrix axis must evaluate to a list");
            }
            if (list.isEmpty() || list.size() > 100) {
                throw new PipelineLimitExceededException("matrix axis must contain 1 to 100 values");
            }
            List<Map<String, Object>> expanded = new ArrayList<>();
            for (Map<String, Object> current : values) {
                for (Object item : list) {
                    Map<String, Object> next = new LinkedHashMap<>(current);
                    next.put(axis.getKey(), item);
                    expanded.add(Map.copyOf(next));
                    if (expanded.size() > matrix.maxInstances()) {
                        throw new PipelineLimitExceededException("matrix expansion exceeds maxInstances");
                    }
                }
            }
            values = expanded;
        }
        for (Map<String, Object> include : matrix.include()) {
            if (!values.contains(include)) {
                values.add(PipelineValues.immutableMap(include));
            }
        }
        values.removeIf(matrix.exclude()::contains);
        if (values.isEmpty()) {
            throw new PipelineLimitExceededException("matrix expansion produced no instances");
        }
        if (values.size() > matrix.maxInstances()) {
            throw new PipelineLimitExceededException("matrix expansion exceeds maxInstances");
        }
        return List.copyOf(values);
    }

    private static List<PipelineInstanceSpec> bases(PipelineStageSnapshot stage, List<Map<String, Object>> matrix) {
        List<String> targets = new ArrayList<>();
        if (stage.kind() == PipelineStageKind.SCRIPT
                && stage.config().agentId() == null
                && !stage.config().agentIds().isEmpty()) {
            stage.config().agentIds().forEach(agent -> targets.add(agent.toString()));
        } else {
            targets.add("");
        }
        List<PipelineInstanceSpec> bases = new ArrayList<>();
        for (Map<String, Object> values : matrix) {
            for (String target : targets) {
                bases.add(withIndices(
                        new PipelineInstanceSpec(
                                "",
                                baseKey(stage, values, target),
                                stage.stageKey(),
                                bases.size(),
                                values,
                                0,
                                null,
                                target),
                        bases.size(),
                        0,
                        null));
            }
        }
        return List.copyOf(bases);
    }

    private static List<Object> items(
            PipelineStageSnapshot stage, PipelineRepeat repeat, Environment environment, Map<String, Object> matrix) {
        Object value = evaluate(repeat.items(), stage, environment, matrix, repeatContext(0, null, List.of()));
        if (!(value instanceof List<?> list)) {
            throw new PipelineConditionInvalidException("FOR_EACH items must evaluate to a list");
        }
        return List.copyOf(list);
    }

    private static boolean booleanExpression(
            String expression,
            PipelineStageSnapshot stage,
            Environment environment,
            PipelineInstanceSpec spec,
            Map<String, Object> repeat) {
        Object value = evaluate(expression, stage, environment, spec.matrixValues(), repeat);
        if (!(value instanceof Boolean result)) {
            throw new PipelineConditionInvalidException("loop condition must evaluate to a boolean");
        }
        return result;
    }

    private static Object evaluate(
            String expression,
            PipelineStageSnapshot stage,
            Environment environment,
            Map<String, Object> matrix,
            Map<String, Object> repeat) {
        Map<String, PipelineExpressionType> parameters = new HashMap<>();
        for (PipelineParameter parameter : environment.parameters().values()) {
            parameters.put(parameter.name(), type(parameter.type()));
        }
        Map<String, PipelineExpressionScope.Stage> stages = new HashMap<>();
        for (String key : environment.allowedStages()) {
            PipelineStageSnapshot definition = environment.definitions().get(key);
            if (definition == null) {
                continue;
            }
            Map<String, PipelineExpressionType> outputs = new HashMap<>();
            for (PipelineOutput output : definition.orchestration().outputs()) {
                outputs.put(output.name(), type(output.type()));
            }
            stages.put(key, PipelineExpressionScope.Stage.of(outputs));
        }
        PipelineExpressionScope scope = new PipelineExpressionScope(
                parameters,
                stages,
                stage.orchestration().matrix() != null || stage.orchestration().repeat() != null,
                stage.orchestration().repeat() != null);
        Map<String, Object> context = context(environment, matrix, repeat);
        return PipelineExpressionEvaluator.evaluate(
                PipelineExpressionCompiler.compile(expression, scope), context, environment.timeout());
    }

    private static Map<String, Object> context(
            Environment environment, Map<String, Object> matrix, Map<String, Object> repeat) {
        Map<String, Object> stages = new HashMap<>();
        for (String key : environment.allowedStages()) {
            PipelineStageSnapshot definition = environment.definitions().get(key);
            if (definition == null) {
                continue;
            }
            stages.put(
                    key,
                    Map.of(
                            "status", environment.stageStatuses().getOrDefault(key, "PENDING"),
                            "attempt", environment.stageAttempts().getOrDefault(key, 0),
                            "outputs", environment.stageOutputs().getOrDefault(key, Map.of())));
        }
        Map<String, Object> context = new HashMap<>();
        context.put("params", environment.parameterValues());
        context.put("vars", Map.of("trigger", environment.trigger().name()));
        context.put("stages", stages);
        context.put(
                "run",
                Map.of(
                        "id", environment.runId().toString(),
                        "trigger", environment.trigger().name(),
                        "chainDepth", environment.chainDepth()));
        context.put(
                "system",
                Map.of(
                        "now",
                        environment.now().toEpochMilli(),
                        "timezone",
                        environment.timezone().getId()));
        context.put("matrix", matrix);
        context.put("repeat", repeat);
        return context;
    }

    private static PipelineInstanceSpec withIndices(
            PipelineInstanceSpec base, int instanceIndex, int repeatIndex, Object item) {
        Map<String, Object> identity = new LinkedHashMap<>();
        identity.put("stage", base.stageKey());
        identity.put("matrix", base.matrixValues());
        identity.put("repeatIndex", repeatIndex);
        identity.put("targetKey", base.targetKey());
        return new PipelineInstanceSpec(
                sha256(PipelineJson.writeValue(identity)),
                base.baseKey(),
                base.stageKey(),
                instanceIndex,
                base.matrixValues(),
                repeatIndex,
                item,
                base.targetKey());
    }

    private static String baseKey(PipelineStageSnapshot stage, Map<String, Object> matrix, String target) {
        Map<String, Object> identity = new LinkedHashMap<>();
        identity.put("stage", stage.stageKey());
        identity.put("matrix", matrix);
        identity.put("targetKey", target);
        return sha256(PipelineJson.writeValue(identity));
    }

    private static String sha256(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }

    private static Map<String, Object> repeatContext(int index, Object item, List<Map<String, Object>> outputs) {
        Map<String, Object> context = new LinkedHashMap<>();
        context.put("index", index);
        context.put("item", item);
        context.put("outputs", outputs);
        return context;
    }

    private static PipelineExpressionType type(PipelineParameter.Type type) {
        return switch (type) {
            case STRING -> PipelineExpressionType.STRING;
            case NUMBER -> PipelineExpressionType.NUMBER;
            case BOOLEAN -> PipelineExpressionType.BOOLEAN;
            case JSON -> PipelineExpressionType.JSON;
            case SECRET -> PipelineExpressionType.SECRET;
        };
    }

    public record Environment(
            Map<String, PipelineParameter> parameters,
            Map<String, Object> parameterValues,
            Map<String, PipelineStageSnapshot> definitions,
            Set<String> allowedStages,
            Map<String, Map<String, Object>> stageOutputs,
            Map<String, String> stageStatuses,
            Map<String, Integer> stageAttempts,
            UUID runId,
            PipelineTriggerSource trigger,
            int chainDepth,
            Instant now,
            ZoneId timezone,
            PipelineFeatures features,
            Duration timeout) {}
}
