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
import com.lightningpom.core.pipeline.PipelineDependency;
import com.lightningpom.core.pipeline.PipelineFailurePolicy;
import com.lightningpom.core.pipeline.PipelineFeatures;
import com.lightningpom.core.pipeline.PipelineJoin;
import com.lightningpom.core.pipeline.PipelineParameter;
import com.lightningpom.core.pipeline.PipelineTriggerSource;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Pure ready/join/condition planner for one v2 graph tick. */
public final class PipelineGraphPlanner {

    private static final Set<String> EDGE_STATUSES = Set.of("SUCCESS", "FAILURE", "PARTIAL", "ANY_TERMINAL", "ALWAYS");

    private PipelineGraphPlanner() {}

    public static Plan plan(
            PipelineDefinitionSnapshot snapshot,
            List<PipelineStageRun> aggregates,
            Map<String, Map<String, Object>> outputs,
            Map<String, Object> parameters,
            UUID runId,
            PipelineTriggerSource trigger,
            int chainDepth,
            Instant now,
            ZoneId timezone,
            PipelineFeatures features,
            Duration expressionTimeout) {
        GraphPlanDraft.Draft draft = new GraphPlanDraft.Draft(snapshot, aggregates, now);
        draft.context =
                context(draft.definitions, draft.rows, outputs, parameters, runId, trigger, chainDepth, now, timezone);
        draft.features = features;
        draft.expressionTimeout = expressionTimeout;
        GraphPlanDraft.planOnSuccess(draft);
        GraphPlanDraft.planFinalizers(draft);

        List<Ready> effectiveReady = draft.ready.stream()
                .filter(item ->
                        !draft.shortCircuitKeys.contains(item.definition().stageKey()))
                .toList();
        boolean pending = draft.rows.values().stream().anyMatch(row -> !row.isTerminal())
                || effectiveReady.stream()
                        .anyMatch(item -> draft.definitions
                                        .get(item.definition().stageKey())
                                        .runIf()
                                == PipelineRunIf.ON_SUCCESS);
        boolean stalled = pending && !draft.waiting && effectiveReady.isEmpty() && draft.failures.isEmpty();
        return new Plan(
                List.copyOf(effectiveReady),
                List.copyOf(draft.skipped),
                List.copyOf(draft.failures),
                List.copyOf(draft.dependencyActions),
                draft.waiting,
                stalled);
    }

    static JoinResult join(
            PipelineStageSnapshot definition,
            Map<String, PipelineStageSnapshot> definitions,
            Map<String, PipelineStageRun> rows,
            Map<String, Set<String>> ancestors,
            PipelineDefinitionOptions options,
            Map<String, Object> context,
            PipelineFeatures features,
            Duration timeout) {
        PipelineJoin join = definition.orchestration().join();
        if (definition.dependsOn().isEmpty()) {
            return new JoinResult(JoinState.READY, "ROOT", null);
        }
        int satisfied = 0;
        int waiting = 0;
        List<String> remaining = new ArrayList<>();
        for (PipelineDependency dependency : definition.dependsOn()) {
            PipelineStageRun row = rows.get(dependency.stageKey());
            if (row == null || !row.isTerminal()) {
                waiting++;
                remaining.add(dependency.stageKey());
                continue;
            }
            try {
                boolean match;
                if (EDGE_STATUSES.contains(dependency.when())) {
                    match = edgeMatches(dependency.when(), row.status());
                } else {
                    Set<String> allowed = new HashSet<>(ancestors.get(dependency.stageKey()));
                    allowed.add(dependency.stageKey());
                    Object value = evaluate(
                            dependency.when(), definition.stageKey(), allowed, definitions, options, context, timeout);
                    match = value instanceof Boolean bool && bool;
                }
                if (match) {
                    satisfied++;
                }
            } catch (RuntimeException failure) {
                return new JoinResult(
                        JoinState.FAILURE, null, new Failure(definition, "EXPRESSION_ERROR", failure.getMessage()));
            }
        }
        PipelineJoin.Mode mode = join.mode() == null ? PipelineJoin.Mode.ALL : join.mode();
        boolean joinsDisabled = false;
        if (mode != PipelineJoin.Mode.ALL && !features.joins()) {
            // The gate closes the optimisation, not the stage: without ANY/QUORUM the join is the plain
            // ALL the operator can reason about, and the run still moves forward. The result string keeps
            // the degradation visible in the run graph instead of pretending the edge was configured as ALL.
            mode = PipelineJoin.Mode.ALL;
            joinsDisabled = true;
        }
        int threshold = mode == PipelineJoin.Mode.QUORUM
                ? join.quorum()
                : mode == PipelineJoin.Mode.ANY ? 1 : definition.dependsOn().size();
        if (satisfied >= threshold) {
            List<String> cancel =
                    mode != PipelineJoin.Mode.ALL && join.cancelRemaining() ? List.copyOf(remaining) : List.of();
            return new JoinResult(JoinState.READY, joinsDisabled ? "ALL(JOINS_DISABLED)" : mode.name(), null, cancel);
        }
        if (mode == PipelineJoin.Mode.ALL) {
            return waiting > 0
                    ? new JoinResult(JoinState.WAITING, "WAITING", null)
                    : new JoinResult(JoinState.SKIP, "UNSATISFIED", null);
        }
        return satisfied + waiting < threshold
                ? new JoinResult(JoinState.SKIP, "UNSATISFIED", null)
                : new JoinResult(JoinState.WAITING, "WAITING", null);
    }

    private static boolean edgeMatches(String when, PipelineStageStatus status) {
        return switch (when) {
            case "SUCCESS" -> status == PipelineStageStatus.SUCCEEDED;
            case "FAILURE" -> status == PipelineStageStatus.FAILED;
            case "PARTIAL" -> status == PipelineStageStatus.PARTIAL;
            case "ANY_TERMINAL" -> true;
            case "ALWAYS" -> true;
            default -> throw new IllegalArgumentException("not a terminal edge status");
        };
    }

    static Set<String> blockedKeys(
            Map<String, PipelineStageSnapshot> definitions,
            Map<String, PipelineStageRun> rows,
            PipelineFailurePolicy defaultPolicy) {
        Map<String, List<String>> dependents = new HashMap<>();
        for (PipelineStageSnapshot definition : definitions.values()) {
            for (PipelineDependency dependency : definition.dependsOn()) {
                dependents
                        .computeIfAbsent(dependency.stageKey(), _ -> new ArrayList<>())
                        .add(definition.stageKey());
            }
        }
        Set<String> blocked = new HashSet<>();
        for (PipelineStageRun row : rows.values()) {
            if (row.status() != PipelineStageStatus.FAILED && row.status() != PipelineStageStatus.PARTIAL) {
                continue;
            }
            PipelineStageSnapshot definition = definitions.get(row.stageKey());
            PipelineFailurePolicy policy = definition == null ? defaultPolicy : definition.failurePolicy();
            if (policy == PipelineFailurePolicy.STOP_PIPELINE) {
                for (PipelineStageSnapshot candidate : definitions.values()) {
                    if (candidate.runIf() == PipelineRunIf.ON_SUCCESS) {
                        blocked.add(candidate.stageKey());
                    }
                }
            } else if (policy == PipelineFailurePolicy.STOP_BRANCH) {
                ArrayDeque<String> pending = new ArrayDeque<>();
                pending.add(row.stageKey());
                while (!pending.isEmpty()) {
                    String key = pending.remove();
                    for (String dependent : dependents.getOrDefault(key, List.of())) {
                        if (blocked.add(dependent)) {
                            pending.add(dependent);
                        }
                    }
                }
            }
        }
        return blocked;
    }

    static ExistingAttempt existingAttempt(PipelineStageRun row) {
        if (row != null && row.status() == PipelineStageStatus.PENDING) {
            return new ExistingAttempt(null, row.currentAttempt() + 1);
        }
        return new ExistingAttempt(row, 1);
    }

    static ExistingRowDecision existingRowDecision(PipelineStageRun row, Instant now) {
        if (row == null) {
            return new ExistingRowDecision(null, false, false);
        }
        if (row.isTerminal()) {
            return new ExistingRowDecision(null, false, true);
        }
        if (row.status() == PipelineStageStatus.QUEUED && row.nextRetryAt() != null) {
            if (now.isBefore(row.nextRetryAt())) {
                return new ExistingRowDecision(null, true, false);
            }
            return new ExistingRowDecision(row.currentAttempt() + 1, false, false);
        }
        return new ExistingRowDecision(null, true, false);
    }

    record ExistingRowDecision(Integer readyAttempt, boolean waiting, boolean terminal) {}

    record ExistingAttempt(PipelineStageRun row, int retryAttempt) {}

    static Map<String, Set<String>> ancestors(
            Map<String, PipelineStageSnapshot> definitions, List<PipelineStageSnapshot> ordered) {
        Map<String, Set<String>> result = new HashMap<>();
        int remaining = ordered.size();
        while (remaining > 0) {
            int progressed = 0;
            for (PipelineStageSnapshot definition : ordered) {
                if (result.containsKey(definition.stageKey())) {
                    continue;
                }
                if (definition.dependsOn().stream()
                        .anyMatch(dependency -> !result.containsKey(dependency.stageKey()))) {
                    continue;
                }
                Set<String> values = new HashSet<>();
                for (PipelineDependency dependency : definition.dependsOn()) {
                    values.add(dependency.stageKey());
                    values.addAll(result.get(dependency.stageKey()));
                }
                result.put(definition.stageKey(), Set.copyOf(values));
                progressed++;
            }
            if (progressed == 0) {
                throw new PipelineGraphInvalidException("pipeline dependency graph contains a cycle");
            }
            remaining -= progressed;
        }
        return result;
    }

    @SuppressWarnings("unchecked")
    static Object evaluate(
            String expression,
            String currentStage,
            Set<String> allowedStages,
            Map<String, PipelineStageSnapshot> definitions,
            PipelineDefinitionOptions options,
            Map<String, Object> context,
            Duration timeout) {
        Map<String, PipelineExpressionScope.Stage> stages = new HashMap<>();
        for (String key : allowedStages) {
            Map<String, PipelineExpressionType> outputs = new HashMap<>();
            for (PipelineOutput output : definitions.get(key).orchestration().outputs()) {
                outputs.put(output.name(), output.expressionType());
            }
            stages.put(key, PipelineExpressionScope.Stage.of(outputs));
        }
        Map<String, PipelineExpressionType> parameters = new HashMap<>();
        for (PipelineParameter parameter : options.parameters()) {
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
        PipelineCompiledExpression compiled = PipelineExpressionCompiler.compile(
                expression, new PipelineExpressionScope(parameters, stages, false, false));
        return PipelineExpressionEvaluator.evaluate(compiled, context, timeout);
    }

    private static Map<String, Object> context(
            Map<String, PipelineStageSnapshot> definitions,
            Map<String, PipelineStageRun> rows,
            Map<String, Map<String, Object>> outputs,
            Map<String, Object> parameters,
            UUID runId,
            PipelineTriggerSource trigger,
            int chainDepth,
            Instant now,
            ZoneId timezone) {
        Map<String, Object> stages = new HashMap<>();
        for (Map.Entry<String, PipelineStageSnapshot> entry : definitions.entrySet()) {
            PipelineStageRun row = rows.get(entry.getKey());
            Map<String, Object> value = new HashMap<>();
            value.put("status", row == null ? "PENDING" : row.status().name());
            value.put("attempt", row == null ? 0 : row.currentAttempt());
            value.put("outputs", outputs.getOrDefault(entry.getKey(), Map.of()));
            stages.put(entry.getKey(), value);
        }
        Map<String, Object> context = new HashMap<>();
        context.put("params", parameters);
        context.put("vars", Map.of("trigger", trigger.name(), "actor", "system"));
        context.put("stages", stages);
        context.put("run", Map.of("id", runId.toString(), "trigger", trigger.name(), "chainDepth", chainDepth));
        context.put("system", Map.of("now", now.toEpochMilli(), "timezone", timezone.getId()));
        return context;
    }

    public record Ready(PipelineStageSnapshot definition, String conditionResult, String joinResult, int attempt) {}

    public record Skip(PipelineStageSnapshot definition, String reason) {}

    public record Failure(PipelineStageSnapshot definition, String code, String message) {}

    public record DependencyAction(PipelineStageSnapshot definition, boolean cancel, String reason) {}

    public record Plan(
            List<Ready> ready,
            List<Skip> skipped,
            List<Failure> failures,
            List<DependencyAction> dependencyActions,
            boolean waiting,
            boolean stalled) {}

    enum JoinState {
        READY,
        WAITING,
        SKIP,
        FAILURE
    }

    record JoinResult(JoinState state, String result, Failure failure, List<String> remaining) {
        private JoinResult(JoinState state, String result, Failure failure) {
            this(state, result, failure, List.of());
        }
    }
}
