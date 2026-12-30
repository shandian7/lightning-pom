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

import com.lightningpom.core.pipeline.PipelineDefinitionOptions;
import com.lightningpom.core.pipeline.PipelineLimitExceededException;
import com.lightningpom.core.pipeline.PipelineParameter;
import com.lightningpom.core.pipeline.PipelineSubPipeline;
import com.lightningpom.core.pipeline.PipelineTriggerSource;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Resolves the explicit parameter, output and artifact mappings of one child-pipeline call. */
public final class PipelineSubPipelineResolver {

    private static final int MAX_MAPPING_BYTES = 1024 * 1024;
    private static final int MAX_ARTIFACTS = 500;

    private PipelineSubPipelineResolver() {}

    public static Map<String, Object> parameters(
            PipelineSubPipeline pipeline,
            PipelineDefinitionSnapshot parent,
            Map<String, Object> parentParameters,
            List<PipelineStageRun> parentRows,
            Map<String, Map<String, Object>> stageOutputs,
            Set<String> allowedStages,
            UUID parentRunId,
            int callDepth,
            PipelineTriggerSource trigger,
            String actor,
            Instant now,
            ZoneId timezone,
            Duration timeout) {
        return parameters(
                pipeline,
                parent,
                parentParameters,
                parentRows,
                stageOutputs,
                allowedStages,
                parentRunId,
                callDepth,
                trigger,
                actor,
                now,
                timezone,
                Map.of(),
                Map.of(),
                timeout);
    }

    public static Map<String, Object> parameters(
            PipelineSubPipeline pipeline,
            PipelineDefinitionSnapshot parent,
            Map<String, Object> parentParameters,
            List<PipelineStageRun> parentRows,
            Map<String, Map<String, Object>> stageOutputs,
            Set<String> allowedStages,
            UUID parentRunId,
            int callDepth,
            PipelineTriggerSource trigger,
            String actor,
            Instant now,
            ZoneId timezone,
            Map<String, Object> matrix,
            Map<String, Object> repeat,
            Duration timeout) {
        Map<String, PipelineExpressionType> parameterTypes = parameterTypes(parent.options());
        Map<String, PipelineExpressionScope.Stage> stages = stages(parent, allowedStages);
        Map<String, Object> context = context(
                parentParameters,
                parentRows,
                stageOutputs,
                parentRunId,
                callDepth,
                trigger,
                actor,
                now,
                timezone,
                matrix,
                repeat);
        Map<String, Object> values = new LinkedHashMap<>();
        int total = 0;
        for (Map.Entry<String, String> mapping : pipeline.parameters().entrySet()) {
            Object value = evaluate(
                    mapping.getValue(),
                    new PipelineExpressionScope(
                            parameterTypes, stages, !matrix.isEmpty() || !repeat.isEmpty(), !repeat.isEmpty()),
                    context,
                    timeout);
            if (value == null) {
                throw new PipelineConditionInvalidException(
                        "sub-pipeline parameter mapping produced null: " + mapping.getKey());
            }
            total = addValue(values, mapping.getKey(), value, total);
        }
        return Map.copyOf(values);
    }

    public static Map<String, Object> outputs(
            PipelineSubPipeline pipeline,
            PipelineDefinitionSnapshot child,
            Map<String, Object> childParameters,
            Map<String, Object> childOutputs,
            Map<String, List<String>> childArtifacts,
            UUID childRunId,
            Instant now,
            ZoneId timezone,
            Duration timeout) {
        Map<String, Object> context = new HashMap<>();
        context.put("params", childParameters);
        context.put("outputs", childOutputs);
        context.put("artifacts", childArtifacts);
        context.put("run", Map.of("id", childRunId.toString(), "trigger", PipelineTriggerSource.PIPELINE.name()));
        context.put("system", Map.of("now", now.toEpochMilli(), "timezone", timezone.getId()));
        PipelineExpressionScope scope =
                new PipelineExpressionScope(parameterTypes(child.options()), Map.of(), false, false);
        Map<String, Object> values = new LinkedHashMap<>();
        int total = 0;
        for (Map.Entry<String, String> mapping : pipeline.outputMapping().entrySet()) {
            Object value = evaluate(mapping.getValue(), scope, context, timeout);
            if (value == null) {
                throw new PipelineConditionInvalidException(
                        "sub-pipeline output mapping produced null: " + mapping.getKey());
            }
            total = addValue(values, mapping.getKey(), value, total);
        }
        return Map.copyOf(values);
    }

    public static Map<String, List<UUID>> artifacts(
            PipelineSubPipeline pipeline, Map<String, List<String>> childArtifacts, Duration timeout) {
        Map<String, Object> context = Map.of("artifacts", childArtifacts);
        PipelineExpressionScope scope = new PipelineExpressionScope(Map.of(), Map.of(), false, false);
        Map<String, List<UUID>> values = new LinkedHashMap<>();
        int total = 0;
        for (Map.Entry<String, String> mapping : pipeline.artifactMapping().entrySet()) {
            Object value = evaluate(mapping.getValue(), scope, context, timeout);
            List<UUID> ids = artifactIds(value);
            if (ids.size() > MAX_ARTIFACTS || total + ids.size() > MAX_ARTIFACTS) {
                throw new PipelineLimitExceededException("sub-pipeline artifact mapping exceeds the run limit");
            }
            total += ids.size();
            values.put(mapping.getKey(), List.copyOf(ids));
        }
        return Map.copyOf(values);
    }

    private static List<UUID> artifactIds(Object value) {
        List<UUID> ids = new ArrayList<>();
        if (value instanceof String text) {
            ids.add(UUID.fromString(text));
        } else if (value instanceof List<?> list) {
            for (Object item : list) {
                if (!(item instanceof String text)) {
                    throw new PipelineConditionInvalidException("artifact mapping must name artifact ids");
                }
                ids.add(UUID.fromString(text));
            }
        } else {
            throw new PipelineConditionInvalidException("artifact mapping must name artifact ids");
        }
        return ids;
    }

    private static int addValue(Map<String, Object> values, String name, Object value, int total) {
        int bytes = PipelineJson.writeValue(value).getBytes(StandardCharsets.UTF_8).length;
        if (bytes > 64 * 1024 || total + bytes > MAX_MAPPING_BYTES) {
            throw new PipelineLimitExceededException("sub-pipeline mapping exceeds its size limit");
        }
        values.put(name, value);
        return total + bytes;
    }

    private static Object evaluate(
            String expression, PipelineExpressionScope scope, Map<String, Object> context, Duration timeout) {
        PipelineCompiledExpression compiled = PipelineExpressionCompiler.compileMapping(expression, scope);
        return PipelineExpressionEvaluator.evaluate(compiled, context, timeout);
    }

    private static Map<String, PipelineExpressionType> parameterTypes(PipelineDefinitionOptions options) {
        Map<String, PipelineExpressionType> types = new HashMap<>();
        for (PipelineParameter parameter : options.parameters()) {
            types.put(
                    parameter.name(),
                    switch (parameter.type()) {
                        case STRING -> PipelineExpressionType.STRING;
                        case NUMBER -> PipelineExpressionType.NUMBER;
                        case BOOLEAN -> PipelineExpressionType.BOOLEAN;
                        case JSON -> PipelineExpressionType.JSON;
                        case SECRET -> PipelineExpressionType.SECRET;
                    });
        }
        return types;
    }

    private static Map<String, PipelineExpressionScope.Stage> stages(
            PipelineDefinitionSnapshot snapshot, Set<String> allowedStages) {
        Map<String, PipelineExpressionScope.Stage> stages = new HashMap<>();
        for (PipelineStageSnapshot definition : snapshot.stages()) {
            if (!allowedStages.contains(definition.stageKey())) {
                continue;
            }
            Map<String, PipelineExpressionType> outputs = new HashMap<>();
            for (PipelineOutput output : definition.orchestration().outputs()) {
                outputs.put(output.name(), output.expressionType());
            }
            stages.put(definition.stageKey(), PipelineExpressionScope.Stage.of(outputs));
        }
        return stages;
    }

    private static Map<String, Object> context(
            Map<String, Object> parameters,
            List<PipelineStageRun> rows,
            Map<String, Map<String, Object>> stageOutputs,
            UUID parentRunId,
            int callDepth,
            PipelineTriggerSource trigger,
            String actor,
            Instant now,
            ZoneId timezone,
            Map<String, Object> matrix,
            Map<String, Object> repeat) {
        Map<String, Object> stages = new HashMap<>();
        for (PipelineStageRun row : rows) {
            if (row.rowRole() != PipelineStageRowRole.AGGREGATE
                    || row.execution().parentStageRunId() != null) {
                continue;
            }
            stages.put(
                    row.stageKey(),
                    Map.of(
                            "status", row.status().name(),
                            "attempt", row.currentAttempt(),
                            "outputs", stageOutputs.getOrDefault(row.stageKey(), Map.of())));
        }
        Map<String, Object> context = new HashMap<>();
        context.put("params", parameters);
        context.put("stages", stages);
        context.put("vars", Map.of("trigger", trigger.name(), "actor", actor == null ? "system" : actor));
        context.put(
                "run",
                Map.of(
                        "id", parentRunId.toString(),
                        "trigger", trigger.name(),
                        "chainDepth", callDepth));
        context.put("system", Map.of("now", now.toEpochMilli(), "timezone", timezone.getId()));
        context.put("matrix", matrix);
        context.put("repeat", repeat);
        return context;
    }
}
