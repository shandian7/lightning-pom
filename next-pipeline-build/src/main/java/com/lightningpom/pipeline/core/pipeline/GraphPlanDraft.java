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
import com.lightningpom.pipeline.core.pipeline.PipelineGraphPlanner.*;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** The mutable draft and the two stage loops behind {@link PipelineGraphPlanner#plan}. */
final class GraphPlanDraft {

    private GraphPlanDraft() {}

    static void planOnSuccess(Draft draft) {
        for (PipelineStageSnapshot definition : draft.ordered) {
            if (definition.runIf() == PipelineRunIf.ON_SUCCESS) {
                planOnSuccessStage(draft, definition);
            }
        }
    }

    private static void planOnSuccessStage(Draft draft, PipelineStageSnapshot definition) {
        PipelineStageRun row = draft.rows.get(definition.stageKey());
        ExistingAttempt existing = PipelineGraphPlanner.existingAttempt(row);
        row = existing.row();
        ExistingRowDecision decision = PipelineGraphPlanner.existingRowDecision(row, draft.now());
        if (decision.terminal()) {
            return;
        }
        if (decision.readyAttempt() != null) {
            draft.ready.add(new Ready(
                    definition,
                    row.execution().conditionResult(),
                    row.execution().joinResult(),
                    decision.readyAttempt()));
            return;
        }
        if (decision.waiting()) {
            draft.waiting = true;
        }
        if (row != null) {
            return;
        }
        if (draft.blocked.contains(definition.stageKey())) {
            draft.skipped.add(new Skip(definition, "PREVIOUS_FAILED"));
            return;
        }
        JoinResult join = PipelineGraphPlanner.join(
                definition,
                draft.definitions,
                draft.rows,
                draft.ancestors,
                draft.snapshot.options(),
                draft.context,
                draft.features,
                draft.expressionTimeout);
        if (join.failure() != null) {
            draft.failures.add(join.failure());
            return;
        }
        if (join.state() == JoinState.SKIP) {
            draft.skipped.add(new Skip(definition, "JOIN_NOT_MET"));
            return;
        }
        if (join.state() == JoinState.WAITING) {
            draft.waiting = true;
            return;
        }
        if (!conditionHolds(draft, definition)) {
            return;
        }
        if (!join.remaining().isEmpty()) {
            addDependencyActions(draft, join);
        }
        draft.ready.add(new Ready(definition, "TRUE", join.result(), existing.retryAttempt()));
    }

    private static boolean conditionHolds(Draft draft, PipelineStageSnapshot definition) {
        if (definition.orchestration().when() == null) {
            return true;
        }
        try {
            Object value = PipelineGraphPlanner.evaluate(
                    definition.orchestration().when(),
                    definition.stageKey(),
                    draft.ancestors.get(definition.stageKey()),
                    draft.definitions,
                    draft.snapshot.options(),
                    draft.context,
                    draft.expressionTimeout);
            if (value instanceof Boolean bool && bool) {
                return true;
            }
            draft.skipped.add(new Skip(definition, "CONDITION_FALSE"));
            return false;
        } catch (RuntimeException failure) {
            draft.failures.add(new Failure(definition, "EXPRESSION_ERROR", failure.getMessage()));
            return false;
        }
    }

    static void addDependencyActions(Draft draft, JoinResult join) {
        for (String dependencyKey : join.remaining()) {
            if (!draft.shortCircuitKeys.add(dependencyKey)) {
                continue;
            }
            PipelineStageRun dependencyRow = draft.rows.get(dependencyKey);
            boolean cancel = dependencyRow != null
                    && (dependencyRow.status() == PipelineStageStatus.RUNNING
                            || dependencyRow.status() == PipelineStageStatus.WAITING_APPROVAL);
            draft.dependencyActions.add(
                    new DependencyAction(draft.definitions.get(dependencyKey), cancel, "JOIN_SHORT_CIRCUIT"));
        }
    }

    static void planFinalizers(Draft draft) {
        boolean nonFinalTerminal = draft.ordered.stream()
                .filter(definition -> definition.runIf() == PipelineRunIf.ON_SUCCESS)
                .allMatch(definition -> {
                    PipelineStageRun row = draft.rows.get(definition.stageKey());
                    return row != null && row.isTerminal();
                });
        boolean abnormal = draft.rows.values().stream().anyMatch(row -> row.status() == PipelineStageStatus.ABNORMAL);
        boolean finalizerStarted = false;
        for (PipelineStageSnapshot definition : draft.ordered) {
            if (definition.runIf() != PipelineRunIf.ON_SUCCESS) {
                finalizerStarted = planFinalizerStage(draft, definition, nonFinalTerminal, abnormal, finalizerStarted);
            }
        }
    }

    private static boolean planFinalizerStage(
            Draft draft,
            PipelineStageSnapshot definition,
            boolean nonFinalTerminal,
            boolean abnormal,
            boolean finalizerStarted) {
        PipelineStageRun row = draft.rows.get(definition.stageKey());
        ExistingAttempt existing = PipelineGraphPlanner.existingAttempt(row);
        row = existing.row();
        ExistingRowDecision decision = PipelineGraphPlanner.existingRowDecision(row, draft.now());
        if (decision.terminal()) {
            return finalizerStarted;
        }
        if (decision.readyAttempt() != null) {
            draft.ready.add(new Ready(definition, "TRUE", "FINALIZER", decision.readyAttempt()));
            return true;
        }
        if (decision.waiting()) {
            draft.waiting = true;
        }
        if (row != null) {
            return true;
        }
        if (!nonFinalTerminal) {
            draft.waiting = true;
            return finalizerStarted;
        }
        if (abnormal) {
            draft.skipped.add(new Skip(definition, "ABNORMAL"));
            return finalizerStarted;
        }
        if (definition.runIf() == PipelineRunIf.ON_FAILURE && !hasFailureLikeRow(draft)) {
            draft.skipped.add(new Skip(definition, "RUN_IF_NOT_MET"));
            return finalizerStarted;
        }
        if (finalizerStarted) {
            draft.waiting = true;
            return true;
        }
        draft.ready.add(new Ready(definition, "TRUE", "FINALIZER", existing.retryAttempt()));
        return true;
    }

    private static boolean hasFailureLikeRow(Draft draft) {
        return draft.rows.values().stream()
                .anyMatch(item ->
                        item.status() == PipelineStageStatus.FAILED || item.status() == PipelineStageStatus.PARTIAL);
    }

    static final class Draft {
        final PipelineDefinitionSnapshot snapshot;
        final List<PipelineStageSnapshot> ordered;
        final Map<String, PipelineStageSnapshot> definitions = new LinkedHashMap<>();
        final Map<String, PipelineStageRun> rows = new HashMap<>();
        final Map<String, Set<String>> ancestors;
        final Set<String> blocked;
        final List<Ready> ready = new ArrayList<>();
        final List<Skip> skipped = new ArrayList<>();
        final List<Failure> failures = new ArrayList<>();
        final List<DependencyAction> dependencyActions = new ArrayList<>();
        final Set<String> shortCircuitKeys = new HashSet<>();
        Map<String, Object> context;
        PipelineFeatures features;
        Duration expressionTimeout;
        boolean waiting;
        final Instant now;

        Draft(PipelineDefinitionSnapshot snapshot, List<PipelineStageRun> aggregates, Instant now) {
            this.snapshot = snapshot;
            this.ordered = snapshot.stages().stream()
                    .sorted(Comparator.comparingInt(PipelineStageSnapshot::positionIndex))
                    .toList();
            for (PipelineStageSnapshot definition : ordered) {
                definitions.put(definition.stageKey(), definition);
            }
            for (PipelineStageRun row : aggregates) {
                if (row.rowRole() == PipelineStageRowRole.AGGREGATE
                        && row.execution().parentStageRunId() == null) {
                    rows.put(row.stageKey(), row);
                }
            }
            this.ancestors = PipelineGraphPlanner.ancestors(definitions, ordered);
            this.blocked = PipelineGraphPlanner.blockedKeys(
                    definitions, rows, snapshot.options().defaultFailurePolicy());
            this.now = now;
        }

        Instant now() {
            return now;
        }
    }
}
