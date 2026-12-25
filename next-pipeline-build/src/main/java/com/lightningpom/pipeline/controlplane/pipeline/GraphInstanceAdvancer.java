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

import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineInstancePlan;
import com.lightningpom.pipeline.core.pipeline.PipelineInstancePlanner;
import com.lightningpom.pipeline.core.pipeline.PipelineInstanceSpec;
import com.lightningpom.pipeline.core.pipeline.PipelineRepeat;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRowRole;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineStageStatus;
import com.lightningpom.pipeline.core.pipeline.PipelineStageWriter;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Advances graph instance loops and due instance retries for a run.
 *
 * <p>Extracted from {@code PipelineGraphInstanceManager}: the manager keeps instance creation, rollup and
 * per-instance failure thresholds, while the loop/retry tick lives here. Behaviour and call order are
 * unchanged.
 */
final class GraphInstanceAdvancer {

    interface Support {
        PipelineStageSnapshot definition(PipelineDefinitionSnapshot snapshot, String stageKey);

        Map<String, Object> readJsonMap(String json);

        PipelineInstancePlan readInstancePlan(PipelineStageRun parent);

        String writeInstancePlan(PipelineInstancePlan plan);

        PipelineInstancePlanner.Environment instanceEnvironment(
                PipelineRun run, PipelineDefinitionSnapshot snapshot, PipelineStageSnapshot definition);

        void createGraphInstanceRows(
                PipelineRun run,
                PipelineStageRun parent,
                PipelineStageSnapshot definition,
                List<PipelineInstanceSpec> specs,
                Instant now);

        void createSkippedGraphInstances(
                PipelineRun run,
                PipelineStageRun parent,
                PipelineStageSnapshot definition,
                List<PipelineInstanceSpec> specs,
                Instant now);

        PipelineStageSnapshot instanceDefinition(PipelineStageSnapshot definition, PipelineInstanceSpec spec);

        Resolved resolveGraph(PipelineRun run, PipelineStageSnapshot definition, List<PipelineStageRun> existing);

        PipelineStageRun graphInstanceAttempt(
                PipelineRun run,
                PipelineStageSnapshot definition,
                PipelineStageRun aggregate,
                PipelineInstanceSpec spec,
                Resolved resolved,
                int attempt,
                Instant now);

        List<PipelineStageRun> topLevelAggregates(List<PipelineStageRun> rows);
    }

    private final PipelineStageWriter stageWriter;
    private final UnitOfWork unitOfWork;
    private final Support support;

    GraphInstanceAdvancer(PipelineStageWriter stageWriter, UnitOfWork unitOfWork, Support support) {
        this.stageWriter = stageWriter;
        this.unitOfWork = unitOfWork;
        this.support = support;
    }

    boolean advanceGraphLoops(
            PipelineRun run, PipelineDefinitionSnapshot snapshot, List<PipelineStageRun> rows, Instant now) {
        boolean changed = false;
        for (PipelineStageRun parent : rows) {
            if (parent.rowRole() != PipelineStageRowRole.AGGREGATE
                    || parent.execution().parentStageRunId() != null
                    || parent.isTerminal()) {
                continue;
            }
            PipelineStageSnapshot definition = support.definition(snapshot, parent.stageKey());
            PipelineRepeat repeat =
                    definition == null ? null : definition.orchestration().repeat();
            if (repeat == null || repeat.mode() != PipelineRepeat.Mode.WHILE) {
                continue;
            }
            PipelineInstancePlan plan = support.readInstancePlan(parent);
            if (plan.complete()) {
                continue;
            }
            List<PipelineStageRun> children = rows.stream()
                    .filter(stage -> stage.rowRole() == PipelineStageRowRole.AGGREGATE
                            && parent.id().equals(stage.execution().parentStageRunId()))
                    .toList();
            if (children.stream().anyMatch(stage -> !stage.isTerminal())) {
                continue;
            }
            Map<String, Map<String, Object>> outputs = new HashMap<>();
            children.forEach(child -> outputs.put(
                    child.execution().instanceKey(),
                    support.readJsonMap(child.execution().outputsJson())));
            int nextIndex = plan.instances().stream()
                            .mapToInt(PipelineInstanceSpec::instanceIndex)
                            .max()
                            .orElse(-1)
                    + 1;
            Optional<PipelineInstanceSpec> next = PipelineInstancePlanner.nextWhile(
                    definition,
                    plan,
                    plan.instances(),
                    outputs,
                    nextIndex,
                    support.instanceEnvironment(run, snapshot, definition));
            long runInstances = rows.stream()
                    .filter(stage -> stage.rowRole() == PipelineStageRowRole.AGGREGATE
                            && stage.execution().parentStageRunId() != null)
                    .count();
            if (next.isPresent() && runInstances >= 500) {
                stageWriter.updateStageAggregate(
                        run.tenantId(),
                        parent.id(),
                        PipelineStageStatus.FAILED,
                        "PIPELINE_LIMIT_EXCEEDED",
                        "run instance expansion exceeds 500",
                        null,
                        parent.currentAttempt(),
                        null,
                        null,
                        parent.execution().outputsJson(),
                        now,
                        now);
                changed = true;
                continue;
            }
            if (next.isPresent()) {
                support.createGraphInstanceRows(run, parent, definition, List.of(next.orElseThrow()), now);
                plan = new PipelineInstancePlan(plan.bases(), append(plan.instances(), next.orElseThrow()), false);
                stageWriter.setStageInstancePlan(run.tenantId(), parent.id(), support.writeInstancePlan(plan), now);
                changed = true;
                continue;
            }
            List<PipelineInstanceSpec> skipped = new ArrayList<>();
            for (PipelineInstanceSpec base : plan.bases()) {
                int last = plan.instances().stream()
                        .filter(spec -> spec.baseKey().equals(base.baseKey()))
                        .mapToInt(PipelineInstanceSpec::repeatIndex)
                        .max()
                        .orElse(-1);
                for (int index = last + 1; index < repeat.maxIterations(); index++) {
                    skipped.add(PipelineInstancePlanner.skipped(
                            base, plan.instances().size() + skipped.size(), index, null));
                }
            }
            if (plan.instances().size() + skipped.size() > 100 || runInstances + skipped.size() > 500) {
                stageWriter.updateStageAggregate(
                        run.tenantId(),
                        parent.id(),
                        PipelineStageStatus.FAILED,
                        "PIPELINE_LIMIT_EXCEEDED",
                        "loop expansion exceeds the stage or run instance limit",
                        null,
                        parent.currentAttempt(),
                        null,
                        null,
                        parent.execution().outputsJson(),
                        now,
                        now);
                changed = true;
                continue;
            }
            if (!skipped.isEmpty()) {
                support.createSkippedGraphInstances(run, parent, definition, skipped, now);
            }
            plan = new PipelineInstancePlan(plan.bases(), append(plan.instances(), skipped), true);
            stageWriter.setStageInstancePlan(run.tenantId(), parent.id(), support.writeInstancePlan(plan), now);
            changed = true;
        }
        return changed;
    }

    boolean startDueGraphInstanceRetries(
            PipelineRun run, PipelineDefinitionSnapshot snapshot, List<PipelineStageRun> rows, Instant now) {
        boolean changed = false;
        for (PipelineStageRun aggregate : rows) {
            if (aggregate.rowRole() != PipelineStageRowRole.AGGREGATE
                    || aggregate.execution().parentStageRunId() == null
                    || aggregate.status() != PipelineStageStatus.QUEUED
                    || aggregate.nextRetryAt() == null
                    || now.isBefore(aggregate.nextRetryAt())) {
                continue;
            }
            PipelineStageRun parent = rows.stream()
                    .filter(stage -> stage.id().equals(aggregate.execution().parentStageRunId()))
                    .findFirst()
                    .orElse(null);
            PipelineStageSnapshot definition = support.definition(snapshot, aggregate.stageKey());
            if (parent == null || definition == null) {
                continue;
            }
            PipelineInstancePlan plan = support.readInstancePlan(parent);
            PipelineInstanceSpec spec = plan.instances().stream()
                    .filter(item ->
                            item.instanceKey().equals(aggregate.execution().instanceKey()))
                    .findFirst()
                    .orElse(null);
            if (spec == null) {
                continue;
            }
            PipelineStageSnapshot attemptDefinition = support.instanceDefinition(definition, spec);
            Resolved resolved;
            try {
                resolved = support.resolveGraph(run, attemptDefinition, support.topLevelAggregates(rows));
            } catch (PipelineExecutor.ReferenceGoneException failure) {
                stageWriter.updateStageAggregate(
                        run.tenantId(),
                        aggregate.id(),
                        PipelineStageStatus.FAILED,
                        "REFERENCE_GONE",
                        PipelineExecutor.bounded(failure.getMessage()),
                        null,
                        aggregate.currentAttempt(),
                        null,
                        "REFERENCE_GONE",
                        aggregate.execution().outputsJson(),
                        now,
                        now);
                changed = true;
                continue;
            }
            int attempt = aggregate.currentAttempt() + 1;
            PipelineStageRun row =
                    support.graphInstanceAttempt(run, attemptDefinition, aggregate, spec, resolved, attempt, now);
            unitOfWork.run(() -> {
                stageWriter.createStage(row, run.fencingToken());
                stageWriter.updateStageAggregate(
                        run.tenantId(),
                        aggregate.id(),
                        PipelineStageStatus.QUEUED,
                        null,
                        null,
                        null,
                        attempt,
                        null,
                        aggregate.execution().lastFailureCode(),
                        aggregate.execution().outputsJson(),
                        null,
                        now);
            });
            changed = true;
        }
        return changed;
    }

    private static List<PipelineInstanceSpec> append(List<PipelineInstanceSpec> values, PipelineInstanceSpec value) {
        List<PipelineInstanceSpec> result = new ArrayList<>(values);
        result.add(value);
        return List.copyOf(result);
    }

    private static List<PipelineInstanceSpec> append(
            List<PipelineInstanceSpec> values, List<PipelineInstanceSpec> additions) {
        List<PipelineInstanceSpec> result = new ArrayList<>(values);
        result.addAll(additions);
        return List.copyOf(result);
    }
}
