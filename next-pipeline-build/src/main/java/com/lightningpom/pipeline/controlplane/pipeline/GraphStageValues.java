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

import com.lightningpom.core.pipeline.PipelineLimitExceededException;
import com.lightningpom.core.pipeline.PipelineParameter;
import com.lightningpom.core.pipeline.PipelineRetry;
import com.lightningpom.core.pipeline.PipelineStageKind;
import com.lightningpom.pipeline.core.pipeline.PipelineArtifactStore;
import com.lightningpom.pipeline.core.pipeline.PipelineCompiledExpression;
import com.lightningpom.pipeline.core.pipeline.PipelineConditionInvalidException;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineExpressionCompiler;
import com.lightningpom.pipeline.core.pipeline.PipelineExpressionEvaluator;
import com.lightningpom.pipeline.core.pipeline.PipelineJson;
import com.lightningpom.pipeline.core.pipeline.PipelineOutput;
import com.lightningpom.pipeline.core.pipeline.PipelineQueueState;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageExecution;
import com.lightningpom.pipeline.core.pipeline.PipelineStageQueries;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRowRole;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineStageStatus;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.ObjectMapper;

/**
 * Row construction, expression evaluation and retry policy of the graph scheduler. Kept separate so the
 * scheduler only orchestrates ticks; behavior, evaluation order and error fallbacks are unchanged.
 */
final class GraphStageValues {

    private static final Logger LOG = LoggerFactory.getLogger(GraphStageValues.class);

    private final PipelineStageQueries stageQueries;
    private final PipelineArtifactStore artifactStore;
    private final Clock clock;
    private final ObjectMapper mapper;
    private final PipelineStagePlanner planner;
    private final PipelineGraphScheduler.StageExecutionPort stages;
    private final PipelineGraphScheduler.GraphPolicyPort policy;

    GraphStageValues(
            PipelineStageQueries stageQueries,
            PipelineArtifactStore artifactStore,
            Clock clock,
            ObjectMapper mapper,
            PipelineStagePlanner planner,
            PipelineGraphScheduler.StageExecutionPort stages,
            PipelineGraphScheduler.GraphPolicyPort policy) {
        this.stageQueries = stageQueries;
        this.artifactStore = artifactStore;
        this.clock = clock;
        this.mapper = mapper;
        this.planner = planner;
        this.stages = stages;
        this.policy = policy;
    }

    private static PipelineDefinitionSnapshot definitionSnapshot(PipelineRun run) {
        return PipelinePayloads.definitionSnapshot(run);
    }

    private static String writeJson(Object value) {
        return PipelinePayloads.writeStageConfig(value);
    }

    PipelineStageRun graphAggregate(
            PipelineRun run,
            PipelineStageSnapshot definition,
            PipelineStageStatus status,
            String code,
            String message,
            String reason,
            Instant now) {
        return graphAggregate(run, definition, status, code, message, reason, "{}", now);
    }

    PipelineStageRun graphAggregate(
            PipelineRun run,
            PipelineStageSnapshot definition,
            PipelineStageStatus status,
            String code,
            String message,
            String reason,
            String matrixValuesJson,
            Instant now) {
        return new PipelineStageRun(
                UUID.randomUUID(),
                run.tenantId(),
                run.id(),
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
                PipelineStageExecution.aggregate(
                        definition.orchestration().retry() == null
                                ? 1
                                : definition.orchestration().retry().maxAttempts(),
                        graphConcurrencyKey(run, definition),
                        matrixValuesJson));
    }

    Map<String, Object> graphParameters(PipelineRun run) {
        try {
            return mapper.readValue(run.execution().parametersJson(), Map.class);
        } catch (RuntimeException failure) {
            throw new IllegalStateException("stored pipeline parameters are invalid", failure);
        }
    }

    Map<String, Map<String, Object>> graphOutputs(List<PipelineStageRun> aggregates) {
        Map<String, Map<String, Object>> outputs = new LinkedHashMap<>();
        for (PipelineStageRun aggregate : aggregates) {
            if (aggregate.execution().parentStageRunId() != null) {
                continue;
            }
            try {
                outputs.put(
                        aggregate.stageKey(),
                        mapper.readValue(aggregate.execution().outputsJson(), Map.class));
            } catch (RuntimeException _) {
                outputs.put(aggregate.stageKey(), Map.of());
            }
        }
        return outputs;
    }

    String graphConcurrencyKey(
            PipelineRun run, PipelineStageSnapshot definition, Map<String, Object> matrix, Map<String, Object> repeat) {
        String template = definition.orchestration().concurrencyKey();
        if (template == null || template.isBlank()) {
            return null;
        }
        String key = template;
        Map<String, Object> parameters = graphParameters(run);
        for (Map.Entry<String, Object> entry : parameters.entrySet()) {
            key = key.replace("${params." + entry.getKey() + "}", String.valueOf(entry.getValue()));
        }
        for (Map.Entry<String, Object> entry : matrix.entrySet()) {
            key = key.replace("${matrix." + entry.getKey() + "}", String.valueOf(entry.getValue()));
        }
        key = key.replace("${repeat.index}", String.valueOf(repeat.getOrDefault("index", 0)));
        if (repeat.get("item") != null) {
            key = key.replace("${repeat.item}", String.valueOf(repeat.get("item")));
        }
        return key.contains("${") ? null : key;
    }

    boolean shouldRetryGraph(
            PipelineRun run,
            PipelineStageSnapshot definition,
            PipelineStageRun attempt,
            PipelineStageStatus status,
            String code) {
        PipelineRetry retry = definition.orchestration().retry();
        if (retry == null
                || attempt.currentAttempt() >= retry.maxAttempts()
                || definition.kind() == PipelineStageKind.APPROVAL
                || definition.kind() == PipelineStageKind.NOTIFY
                || definition.kind() == PipelineStageKind.RELEASE) {
            return false;
        }
        PipelineRetry.On reason = "TIMEOUT".equals(code)
                ? PipelineRetry.On.TIMEOUT
                : status == PipelineStageStatus.ABNORMAL
                        ? PipelineRetry.On.ABNORMAL
                        : status == PipelineStageStatus.FAILED ? PipelineRetry.On.FAILED : null;
        if (reason == null || !retry.retryOn().contains(reason)) {
            return false;
        }
        if (retry.retryIf() == null) {
            return true;
        }
        try {
            PipelineCompiledExpression expression = PipelineExpressionCompiler.compile(
                    retry.retryIf(),
                    GraphExpressions.scope(
                            definitionSnapshot(run),
                            attempt.execution().parentStageRunId() != null,
                            attempt.execution().parentStageRunId() != null));
            Object value = PipelineExpressionEvaluator.evaluate(
                    expression,
                    GraphExpressions.context(
                            new GraphExpressions.Inputs(stageQueries, artifactStore, clock),
                            run,
                            attempt,
                            status,
                            graphParameters(run)),
                    policy.expressionTimeout());
            return value instanceof Boolean bool && bool;
        } catch (RuntimeException failure) {
            LOG.warn("pipeline retry condition failed for stage {}", definition.stageKey(), failure);
            return false;
        }
    }

    Duration retryDelay(PipelineStageSnapshot definition, int attempt) {
        PipelineRetry retry = definition.orchestration().retry();
        long base = retry.initialDelaySeconds();
        if (retry.backoff() == PipelineRetry.Backoff.EXPONENTIAL) {
            base = Math.min(retry.maxDelaySeconds(), base * (1L << Math.min(attempt - 1, 20)));
        }
        long jitter = Math.round(base * (ThreadLocalRandom.current().nextDouble(0.8, 1.2) - 1));
        return Duration.ofSeconds(Math.max(0, Math.min(retry.maxDelaySeconds(), base + jitter)));
    }

    String evaluateGraphOutputs(PipelineRun run, PipelineStageSnapshot definition, PipelineStageRun attempt) {
        if (definition.kind() == PipelineStageKind.PIPELINE) {
            return attempt.execution().outputsJson();
        }
        if (definition.orchestration().outputs().isEmpty()) {
            return attempt.execution().outputsJson();
        }
        Map<String, Object> values = new LinkedHashMap<>();
        long total = stageQueries.stages(run.tenantId(), run.id()).stream()
                .filter(stage -> stage.rowRole() == PipelineStageRowRole.AGGREGATE
                        && !stage.id().equals(attempt.aggregateStageRunId()))
                .mapToLong(stage -> stage.execution().outputsJson().getBytes(StandardCharsets.UTF_8).length)
                .sum();
        for (PipelineOutput output : definition.orchestration().outputs()) {
            try {
                String source = output.from();
                String expression =
                        source.startsWith("$") ? "jsonPath(result, " + mapper.writeValueAsString(source) + ")" : source;
                Object value = PipelineExpressionEvaluator.evaluate(
                        PipelineExpressionCompiler.compile(
                                expression,
                                GraphExpressions.scope(
                                        definitionSnapshot(run),
                                        attempt.execution().parentStageRunId() != null,
                                        attempt.execution().parentStageRunId() != null)),
                        GraphExpressions.context(
                                new GraphExpressions.Inputs(stageQueries, artifactStore, clock),
                                run,
                                attempt,
                                PipelineStageStatus.SUCCEEDED,
                                graphParameters(run)),
                        policy.expressionTimeout());
                if (value == null || !matchesOutputType(output.type(), value)) {
                    throw new PipelineConditionInvalidException("output type is invalid");
                }
                String json = mapper.writeValueAsString(value);
                int bytes = json.getBytes(StandardCharsets.UTF_8).length;
                if (bytes > 64 * 1024 || total + bytes > 1024 * 1024) {
                    throw new PipelineLimitExceededException("output size limit exceeded");
                }
                total += bytes;
                values.put(output.name(), value);
            } catch (RuntimeException failure) {
                LOG.warn("pipeline output evaluation failed for stage {}", definition.stageKey(), failure);
                return null;
            }
        }
        return writeJson(values);
    }

    boolean matchesOutputType(PipelineParameter.Type type, Object value) {
        return switch (type) {
            case STRING -> value instanceof String;
            case NUMBER -> value instanceof Number;
            case BOOLEAN -> value instanceof Boolean;
            case JSON -> value instanceof Map<?, ?> || value instanceof List<?>;
            case SECRET -> value instanceof String;
        };
    }

    PipelineStageRun graphAttempt(
            PipelineRun run,
            PipelineStageSnapshot definition,
            PipelineStageRun aggregate,
            Resolved resolved,
            int attempt,
            Instant now) {
        PipelineStageExecution execution = new PipelineStageExecution(
                "",
                0,
                "{}",
                aggregate.execution().maxAttempts(),
                attempt,
                null,
                null,
                PipelineStageRowRole.ATTEMPT,
                aggregate.id(),
                null,
                null,
                null,
                null,
                "{}",
                graphConcurrencyKey(run, definition),
                PipelineQueueState.WAITING,
                run.execution().priority(),
                now,
                now.plusSeconds(planner.queueTtlSeconds(run)),
                null,
                null);
        return stages.stageAttempt(run, definition, "", resolved, attempt, now, execution);
    }

    String graphConcurrencyKey(PipelineRun run, PipelineStageSnapshot definition) {
        return graphConcurrencyKey(run, definition, Map.of(), Map.of());
    }
}
