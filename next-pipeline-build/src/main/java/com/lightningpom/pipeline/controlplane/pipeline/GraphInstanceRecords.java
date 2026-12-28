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
import com.lightningpom.core.pipeline.PipelineStageKind;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineInstancePlan;
import com.lightningpom.pipeline.core.pipeline.PipelineInstancePlanner;
import com.lightningpom.pipeline.core.pipeline.PipelineInstanceSpec;
import com.lightningpom.pipeline.core.pipeline.PipelineMatrix;
import com.lightningpom.pipeline.core.pipeline.PipelineOutput;
import com.lightningpom.pipeline.core.pipeline.PipelineRepeat;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageConfig;
import com.lightningpom.pipeline.core.pipeline.PipelineStageQueries;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRowRole;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineStageStatus;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.ZoneId;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/**
 * Instance definitions, plan serialization, environment assembly and rollup value aggregation for graph
 * instance stages. Moved out of the manager so each concern reads on its own; behavior is unchanged.
 */
final class GraphInstanceRecords {

    private final PipelineStageQueries stageQueries;
    private final Clock clock;
    private final ObjectMapper mapper;
    private final PipelineGraphInstanceManager.Host host;

    GraphInstanceRecords(
            PipelineStageQueries stageQueries,
            Clock clock,
            ObjectMapper mapper,
            PipelineGraphInstanceManager.Host host) {
        this.stageQueries = stageQueries;
        this.clock = clock;
        this.mapper = mapper;
        this.host = host;
    }

    public PipelineStageSnapshot instanceDefinition(PipelineStageSnapshot definition, PipelineInstanceSpec spec) {
        return instanceDefinition(definition, spec.targetKey());
    }

    PipelineStageSnapshot instanceDefinition(PipelineStageSnapshot definition, String targetKey) {
        return targetKey.isEmpty() ? definition : scriptTargetDefinition(definition, targetKey);
    }

    PipelineStageSnapshot scriptTargetDefinition(PipelineStageSnapshot definition, String targetKey) {
        if (definition.kind() != PipelineStageKind.SCRIPT || targetKey.isEmpty()) {
            return definition;
        }
        PipelineStageConfig config = PipelineStageConfig.script(
                definition.config().scriptId(),
                UUID.fromString(targetKey),
                definition.config().variables(),
                definition.config().secretRefs(),
                definition.config().environment());
        return new PipelineStageSnapshot(
                definition.stageKey(),
                definition.kind(),
                definition.positionIndex(),
                definition.configVersion(),
                config,
                definition.failurePolicy(),
                definition.runIf(),
                definition.timeoutSeconds(),
                definition.enabled(),
                definition.parallelGroup(),
                definition.dependsOn(),
                definition.orchestration());
    }

    Map<String, Object> repeatValues(PipelineInstanceSpec spec) {
        Map<String, Object> repeat = new LinkedHashMap<>();
        repeat.put("index", spec.repeatIndex());
        repeat.put("item", spec.repeatItem());
        repeat.put("outputs", List.of());
        return repeat;
    }

    String instanceValuesJson(PipelineInstanceSpec spec) {
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("matrix", spec.matrixValues());
        values.put("repeatIndex", spec.repeatIndex());
        values.put("repeatItem", spec.repeatItem());
        values.put("targetKey", spec.targetKey());
        try {
            return mapper.writeValueAsString(values);
        } catch (JacksonException failure) {
            throw new IllegalStateException("instance values cannot be serialized", failure);
        }
    }

    static PipelineStageStatus aggregateInstanceStatus(
            PipelineStageSnapshot definition, List<PipelineStageRun> children) {
        if (children.stream().anyMatch(stage -> stage.status() == PipelineStageStatus.ABNORMAL)) {
            return PipelineStageStatus.ABNORMAL;
        }
        PipelineMatrix matrix = definition.orchestration().matrix();
        PipelineMatrix.FailureMode mode = failureMode(definition, matrix);
        long successes = children.stream()
                .filter(stage -> stage.status() == PipelineStageStatus.SUCCEEDED)
                .count();
        if (mode == PipelineMatrix.FailureMode.ANY && successes >= 1) {
            return PipelineStageStatus.SUCCEEDED;
        }
        if (mode == PipelineMatrix.FailureMode.QUORUM && quorumSatisfied(definition, matrix, successes)) {
            return PipelineStageStatus.SUCCEEDED;
        }
        if (children.stream().anyMatch(stage -> stage.status() == PipelineStageStatus.FAILED)) {
            return PipelineStageStatus.FAILED;
        }
        if (children.stream().anyMatch(stage -> stage.status() == PipelineStageStatus.PARTIAL)) {
            return PipelineStageStatus.PARTIAL;
        }
        if (children.stream().allMatch(stage -> stage.status() == PipelineStageStatus.CANCELLED)) {
            return PipelineStageStatus.CANCELLED;
        }
        if (children.stream().allMatch(stage -> stage.status() == PipelineStageStatus.SKIPPED)) {
            return PipelineStageStatus.SKIPPED;
        }
        return PipelineStageStatus.SUCCEEDED;
    }

    private static PipelineMatrix.FailureMode failureMode(PipelineStageSnapshot definition, PipelineMatrix matrix) {
        if (matrix != null) {
            return matrix.failureMode();
        }
        PipelineRepeat repeat = definition.orchestration().repeat();
        return repeat != null ? repeat.failureMode() : PipelineMatrix.FailureMode.ALL;
    }

    private static boolean quorumSatisfied(PipelineStageSnapshot definition, PipelineMatrix matrix, long successes) {
        Integer repeatLimit = definition.orchestration().repeat().maxFailures();
        int quorum = matrix != null ? matrix.quorum() : repeatLimit == null ? 1 : repeatLimit;
        return successes >= quorum;
    }

    String aggregateInstanceOutputs(
            PipelineStageSnapshot definition, List<PipelineStageRun> children, long existingOutputBytes) {
        if (definition.orchestration().outputs().isEmpty()) {
            return "{}";
        }
        Map<String, Object> result = new LinkedHashMap<>();
        long total = existingOutputBytes;
        for (PipelineOutput output : definition.orchestration().outputs()) {
            PipelineMatrix.Collect collect = effectiveCollect(definition, output);
            Object value = collectValues(children, output.name(), collect);
            if (!acceptableOutput(collect, output, value)) {
                return null;
            }
            long bytes = host.writeJson(value).getBytes(StandardCharsets.UTF_8).length;
            if (bytes > 64 * 1024 || total + bytes > 1024 * 1024) {
                return null;
            }
            total += bytes;
            result.put(output.name(), value);
        }
        return host.writeJson(result);
    }

    private Object collectValues(List<PipelineStageRun> children, String outputName, PipelineMatrix.Collect collect) {
        if (collect == PipelineMatrix.Collect.MAP) {
            return collectMap(children, outputName);
        }
        List<Object> values = succeededMaps(children).stream()
                .map(map -> map.get(outputName))
                .filter(value -> value != null)
                .toList();
        return switch (collect) {
            case LIST -> values;
            case FIRST -> values.isEmpty() ? null : values.getFirst();
            default -> throw new IllegalStateException("unhandled collect mode " + collect);
        };
    }

    private List<Map<String, Object>> succeededMaps(List<PipelineStageRun> children) {
        return children.stream()
                .filter(stage -> stage.status() == PipelineStageStatus.SUCCEEDED)
                .map(stage -> host.readJsonMap(stage.execution().outputsJson()))
                .toList();
    }

    private Map<String, Object> collectMap(List<PipelineStageRun> children, String outputName) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (PipelineStageRun child : children) {
            if (child.status() != PipelineStageStatus.SUCCEEDED) {
                continue;
            }
            Object value = host.readJsonMap(child.execution().outputsJson()).get(outputName);
            if (value != null) {
                map.put(child.execution().instanceKey(), value);
            }
        }
        return Collections.unmodifiableMap(map);
    }

    private boolean acceptableOutput(PipelineMatrix.Collect collect, PipelineOutput output, Object value) {
        if (value == null) {
            return false;
        }
        if (collect == PipelineMatrix.Collect.FIRST) {
            return host.matchesOutputType(output.type(), value);
        }
        return output.type() == PipelineParameter.Type.JSON;
    }

    PipelineMatrix.Collect effectiveCollect(PipelineStageSnapshot definition, PipelineOutput output) {
        if (output.collect() == PipelineMatrix.Collect.FIRST || output.collect() == PipelineMatrix.Collect.MAP) {
            return output.collect();
        }
        PipelineRepeat repeat = definition.orchestration().repeat();
        if (repeat != null && repeat.collect() != null) {
            String selected = repeat.collect().startsWith("outputs.")
                    ? repeat.collect().substring("outputs.".length())
                    : repeat.collect();
            if (selected.equals(output.name())) {
                return PipelineMatrix.Collect.LIST;
            }
        }
        PipelineMatrix matrix = definition.orchestration().matrix();
        return matrix == null ? PipelineMatrix.Collect.LIST : matrix.collect();
    }

    PipelineInstancePlanner.Environment instanceEnvironment(
            PipelineRun run, PipelineDefinitionSnapshot snapshot, PipelineStageSnapshot stage) {
        Map<String, PipelineStageSnapshot> definitions = new LinkedHashMap<>();
        snapshot.stages().forEach(definition -> definitions.put(definition.stageKey(), definition));
        List<PipelineStageRun> rows = stageQueries.stages(run.tenantId(), run.id());
        Map<String, PipelineStageRun> topLevel = new HashMap<>();
        rows.stream()
                .filter(row -> row.rowRole() == PipelineStageRowRole.AGGREGATE
                        && row.execution().parentStageRunId() == null)
                .forEach(row -> topLevel.put(row.stageKey(), row));
        Map<String, Map<String, Object>> outputs = new HashMap<>();
        Map<String, String> statuses = new HashMap<>();
        Map<String, Integer> attempts = new HashMap<>();
        topLevel.forEach((key, row) -> {
            outputs.put(key, host.readJsonMap(row.execution().outputsJson()));
            statuses.put(key, row.status().name());
            attempts.put(key, row.currentAttempt());
        });
        Map<String, PipelineParameter> parameters = new LinkedHashMap<>();
        snapshot.options().parameters().forEach(parameter -> parameters.put(parameter.name(), parameter));
        return new PipelineInstancePlanner.Environment(
                parameters,
                host.graphParameters(run),
                definitions,
                host.ancestorKeys(snapshot, stage.stageKey()),
                outputs,
                statuses,
                attempts,
                run.id(),
                run.triggerSource(),
                run.execution().chainDepth(),
                clock.instant(),
                ZoneId.systemDefault(),
                host.features(),
                host.expressionTimeout());
    }

    public List<PipelineStageRun> topLevelAggregates(List<PipelineStageRun> rows) {
        return rows.stream()
                .filter(stage -> stage.rowRole() == PipelineStageRowRole.AGGREGATE
                        && stage.execution().parentStageRunId() == null)
                .toList();
    }

    public PipelineInstancePlan readInstancePlan(PipelineStageRun parent) {
        try {
            return mapper.readValue(parent.execution().matrixValuesJson(), PipelineInstancePlan.class);
        } catch (JacksonException failure) {
            throw new IllegalStateException("stored pipeline instance plan is invalid", failure);
        }
    }

    public String writeInstancePlan(PipelineInstancePlan plan) {
        try {
            return mapper.writeValueAsString(plan);
        } catch (JacksonException failure) {
            throw new IllegalStateException("pipeline instance plan cannot be serialized", failure);
        }
    }
}
