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

import com.lightningpom.core.pipeline.PipelineParameter;
import com.lightningpom.pipeline.core.pipeline.PipelineArtifactStore;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineExpressionScope;
import com.lightningpom.pipeline.core.pipeline.PipelineExpressionType;
import com.lightningpom.pipeline.core.pipeline.PipelineOutput;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageQueries;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRowRole;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineStageStatus;
import java.time.Clock;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Builds the scope and context that graph stage retry/output expressions are evaluated against.
 *
 * <p>Extracted from {@code PipelineGraphScheduler} verbatim; the scheduler keeps scheduling and delegates
 * expression-shape concerns here.
 */
final class GraphExpressions {

    private GraphExpressions() {}

    /** The narrow store facets and clock the context needs. */
    record Inputs(PipelineStageQueries stages, PipelineArtifactStore artifacts, Clock clock) {}

    static PipelineExpressionScope scope(
            PipelineDefinitionSnapshot snapshot, boolean matrixContext, boolean repeatContext) {
        Map<String, PipelineExpressionType> parameters = new HashMap<>();
        for (PipelineParameter parameter : snapshot.options().parameters()) {
            parameters.put(
                    parameter.name(),
                    switch (parameter.type()) {
                        case STRING -> PipelineExpressionType.STRING;
                        case NUMBER -> PipelineExpressionType.NUMBER;
                        case BOOLEAN -> PipelineExpressionType.BOOLEAN;
                        case JSON -> PipelineExpressionType.JSON;
                        case SECRET -> PipelineExpressionType.SECRET;
                    });
        }
        Map<String, PipelineExpressionScope.Stage> stages = new HashMap<>();
        for (PipelineStageSnapshot definition : snapshot.stages()) {
            Map<String, PipelineExpressionType> outputs = new HashMap<>();
            for (PipelineOutput output : definition.orchestration().outputs()) {
                outputs.put(output.name(), output.expressionType());
            }
            stages.put(definition.stageKey(), PipelineExpressionScope.Stage.of(outputs));
        }
        return new PipelineExpressionScope(parameters, stages, matrixContext, repeatContext);
    }

    static Map<String, Object> context(
            Inputs inputs,
            PipelineRun run,
            PipelineStageRun attempt,
            PipelineStageStatus status,
            Map<String, Object> params) {
        PipelineDefinitionSnapshot snapshot = PipelinePayloads.definitionSnapshot(run);
        List<PipelineStageRun> rows = inputs.stages().stages(run.tenantId(), run.id());
        Map<String, Object> stages = new HashMap<>();
        for (PipelineStageSnapshot definition : snapshot.stages()) {
            PipelineStageRun row = rows.stream()
                    .filter(item -> item.stageKey().equals(definition.stageKey())
                            && item.rowRole() == PipelineStageRowRole.AGGREGATE
                            && item.execution().parentStageRunId() == null)
                    .findFirst()
                    .orElse(null);
            Map<String, Object> value = new HashMap<>();
            value.put("status", row == null ? "PENDING" : row.status().name());
            value.put("attempt", row == null ? 0 : row.currentAttempt());
            value.put(
                    "outputs",
                    row == null ? Map.of() : readJsonMap(row.execution().outputsJson()));
            stages.put(definition.stageKey(), value);
        }
        Map<String, Object> result = new HashMap<>();
        result.put("status", status.name());
        result.put("attempt", attempt.currentAttempt());
        result.put(
                "buildRunId",
                attempt.buildRunId() == null ? null : attempt.buildRunId().toString());
        result.put(
                "commandRunId",
                attempt.commandRunId() == null ? null : attempt.commandRunId().toString());
        result.put("releaseBatchIds", inputs.artifacts().releaseBatchIds(run.tenantId(), attempt.id()));
        Map<String, Object> context = new HashMap<>();
        context.put("params", params);
        context.put("vars", Map.of("trigger", run.triggerSource().name()));
        context.put("stages", stages);
        context.put(
                "run",
                Map.of(
                        "id",
                        run.id().toString(),
                        "trigger",
                        run.triggerSource().name(),
                        "chainDepth",
                        run.execution().chainDepth()));
        context.put(
                "system",
                Map.of(
                        "now",
                        inputs.clock().instant().toEpochMilli(),
                        "timezone",
                        ZoneId.systemDefault().getId()));
        context.put("result", result);
        Map<String, Object> instanceValues = readJsonMap(attempt.execution().matrixValuesJson());
        Map<String, Object> repeat = new LinkedHashMap<>();
        Object repeatIndex = instanceValues.getOrDefault("repeatIndex", 0);
        repeat.put("index", repeatIndex);
        repeat.put("item", instanceValues.get("repeatItem"));
        List<Map<String, Object>> priorOutputs = new ArrayList<>();
        if (attempt.execution().parentStageRunId() != null) {
            int currentIndex = repeatIndex instanceof Number number ? number.intValue() : 0;
            rows.stream()
                    .filter(row -> row.rowRole() == PipelineStageRowRole.AGGREGATE
                            && attempt.execution()
                                    .parentStageRunId()
                                    .equals(row.execution().parentStageRunId())
                            && row.status() == PipelineStageStatus.SUCCEEDED)
                    .sorted(Comparator.comparingInt(row ->
                            readJsonMap(row.execution().matrixValuesJson()).getOrDefault("repeatIndex", 0)
                                            instanceof Number number
                                    ? number.intValue()
                                    : 0))
                    .filter(row -> {
                        Object index =
                                readJsonMap(row.execution().matrixValuesJson()).getOrDefault("repeatIndex", 0);
                        return index instanceof Number number && number.intValue() < currentIndex;
                    })
                    .map(row -> readJsonMap(row.execution().outputsJson()))
                    .forEach(priorOutputs::add);
        }
        repeat.put("outputs", List.copyOf(priorOutputs));
        context.put("matrix", instanceValues.getOrDefault("matrix", Map.of()));
        context.put("repeat", repeat);
        return context;
    }

    private static Map<String, Object> readJsonMap(String json) {
        return PipelinePayloads.readMap(json);
    }
}
