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

import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineMatrix;
import com.lightningpom.pipeline.core.pipeline.PipelineRepeat;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineRunQueries;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRowRole;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineStageStatus;
import com.lightningpom.pipeline.core.pipeline.PipelineStageStore;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/** Rolls instance children up into their parent aggregate: thresholds, cancellations and final outputs. */
final class GraphInstanceRollup {

    private final PipelineStageStore stageStore;
    private final PipelineRunQueries runQueries;
    private final Clock clock;
    private final PipelineGraphInstanceManager.Host host;
    private final GraphInstanceRecords records;
    private final PipelineCancellationDispatcher cancellations;

    GraphInstanceRollup(
            PipelineStageStore stageStore,
            PipelineRunQueries runQueries,
            Clock clock,
            PipelineGraphInstanceManager.Host host,
            GraphInstanceRecords records,
            PipelineCancellationDispatcher cancellations) {
        this.stageStore = stageStore;
        this.runQueries = runQueries;
        this.clock = clock;
        this.host = host;
        this.records = records;
        this.cancellations = cancellations;
    }

    void rollupGraphInstances(
            PipelineRun run, PipelineDefinitionSnapshot snapshot, List<PipelineStageRun> rows, Instant now) {
        for (PipelineStageRun parent : rows) {
            if (parent.rowRole() != PipelineStageRowRole.AGGREGATE
                    || parent.execution().parentStageRunId() != null
                    || parent.isTerminal()) {
                continue;
            }
            PipelineStageSnapshot definition = host.definition(snapshot, parent.stageKey());
            if (definition == null) {
                continue;
            }
            List<PipelineStageRun> children = rows.stream()
                    .filter(stage -> stage.rowRole() == PipelineStageRowRole.AGGREGATE
                            && parent.id().equals(stage.execution().parentStageRunId()))
                    .sorted(Comparator.comparingInt(stage -> stage.execution().instanceIndex()))
                    .toList();
            if (children.isEmpty()) {
                if (definition.orchestration().repeat() != null) {
                    boolean whileLoop = definition.orchestration().repeat().mode() == PipelineRepeat.Mode.WHILE;
                    stageStore.updateStageAggregate(
                            run.tenantId(),
                            parent.id(),
                            whileLoop ? PipelineStageStatus.RUNNING : PipelineStageStatus.SKIPPED,
                            null,
                            null,
                            whileLoop ? null : "LOOP_NOT_RUN",
                            1,
                            null,
                            null,
                            "{}",
                            whileLoop ? null : now,
                            now);
                }
                continue;
            }
            if (enforceInstanceFailureThreshold(run, definition, children, now)) {
                continue;
            }
            if (children.stream().anyMatch(stage -> !stage.isTerminal())) {
                if (parent.status() != PipelineStageStatus.RUNNING) {
                    stageStore.updateStageAggregate(
                            run.tenantId(),
                            parent.id(),
                            PipelineStageStatus.RUNNING,
                            null,
                            null,
                            null,
                            children.stream()
                                    .mapToInt(PipelineStageRun::currentAttempt)
                                    .max()
                                    .orElse(1),
                            null,
                            parent.execution().lastFailureCode(),
                            parent.execution().outputsJson(),
                            null,
                            now);
                }
                continue;
            }
            if (definition.orchestration().repeat() != null
                    && definition.orchestration().repeat().mode() == PipelineRepeat.Mode.WHILE
                    && !records.readInstancePlan(parent).complete()) {
                stageStore.updateStageAggregate(
                        run.tenantId(),
                        parent.id(),
                        PipelineStageStatus.RUNNING,
                        null,
                        null,
                        null,
                        children.stream()
                                .mapToInt(PipelineStageRun::currentAttempt)
                                .max()
                                .orElse(1),
                        null,
                        parent.execution().lastFailureCode(),
                        parent.execution().outputsJson(),
                        null,
                        now);
                continue;
            }
            PipelineStageStatus status = records.aggregateInstanceStatus(definition, children);
            long existingOutputBytes = rows.stream()
                    .filter(stage -> stage.rowRole() == PipelineStageRowRole.AGGREGATE
                            && stage.execution().parentStageRunId() == null
                            && !stage.id().equals(parent.id()))
                    .mapToLong(stage -> stage.execution().outputsJson().getBytes(StandardCharsets.UTF_8).length)
                    .sum();
            String outputs = records.aggregateInstanceOutputs(definition, children, existingOutputBytes);
            String code = null;
            String message = null;
            String reason = null;
            if (status == PipelineStageStatus.SUCCEEDED && outputs == null) {
                status = PipelineStageStatus.FAILED;
                code = "OUTPUT_INVALID";
                message = "instance output aggregation failed";
            } else if (status == PipelineStageStatus.SKIPPED) {
                reason = "LOOP_NOT_RUN";
            }
            stageStore.updateStageAggregate(
                    run.tenantId(),
                    parent.id(),
                    status,
                    code,
                    message,
                    reason,
                    children.stream()
                            .mapToInt(PipelineStageRun::currentAttempt)
                            .max()
                            .orElse(1),
                    null,
                    code,
                    outputs == null ? parent.execution().outputsJson() : outputs,
                    now,
                    now);
        }
    }

    void rollupCancelledGraphInstances(
            PipelineRun run, PipelineDefinitionSnapshot snapshot, List<PipelineStageRun> rows) {
        Instant now = clock.instant();
        for (PipelineStageRun parent : rows) {
            if (parent.rowRole() != PipelineStageRowRole.AGGREGATE
                    || parent.execution().parentStageRunId() != null
                    || parent.isTerminal()) {
                continue;
            }
            List<PipelineStageRun> children = rows.stream()
                    .filter(stage -> stage.rowRole() == PipelineStageRowRole.AGGREGATE
                            && parent.id().equals(stage.execution().parentStageRunId()))
                    .toList();
            if (children.isEmpty() || children.stream().anyMatch(stage -> !stage.isTerminal())) {
                continue;
            }
            PipelineStageSnapshot definition = host.definition(snapshot, parent.stageKey());
            PipelineStageStatus status = definition == null
                    ? PipelineStageStatus.CANCELLED
                    : records.aggregateInstanceStatus(definition, children);
            String outputs = definition == null ? "{}" : records.aggregateInstanceOutputs(definition, children, 0);
            stageStore.updateStageAggregate(
                    run.tenantId(),
                    parent.id(),
                    status,
                    null,
                    null,
                    null,
                    children.stream()
                            .mapToInt(PipelineStageRun::currentAttempt)
                            .max()
                            .orElse(1),
                    null,
                    null,
                    outputs == null ? "{}" : outputs,
                    now,
                    now);
        }
    }

    private boolean enforceInstanceFailureThreshold(
            PipelineRun run, PipelineStageSnapshot definition, List<PipelineStageRun> children, Instant now) {
        PipelineMatrix matrix = definition.orchestration().matrix();
        PipelineRepeat repeat = definition.orchestration().repeat();
        PipelineMatrix.FailureMode mode = matrix != null
                ? matrix.failureMode()
                : repeat != null ? repeat.failureMode() : PipelineMatrix.FailureMode.ALL;
        Integer maxFailures = matrix != null ? matrix.maxFailures() : repeat != null ? repeat.maxFailures() : null;
        if (maxFailures == null && mode == PipelineMatrix.FailureMode.ALL) {
            maxFailures = 1;
        }
        if (maxFailures == null) {
            return false;
        }
        long failures = children.stream()
                .filter(stage ->
                        stage.status() == PipelineStageStatus.FAILED || stage.status() == PipelineStageStatus.PARTIAL)
                .count();
        if (failures < maxFailures) {
            return false;
        }
        boolean changed = false;
        List<PipelineStageRun> rows = stageStore.stages(run.tenantId(), run.id());
        for (PipelineStageRun child : children) {
            if (child.isTerminal()) {
                continue;
            }
            PipelineStageRun attempt = rows.stream()
                    .filter(stage -> stage.rowRole() == PipelineStageRowRole.ATTEMPT
                            && child.id().equals(stage.aggregateStageRunId())
                            && stage.currentAttempt() == child.currentAttempt())
                    .findFirst()
                    .orElse(null);
            if (attempt != null && attempt.status() == PipelineStageStatus.RUNNING) {
                changed |= stageStore.requestStageCancel(
                        run.tenantId(), attempt.id(), UUID.randomUUID().toString(), now);
            } else if (attempt != null && attempt.status() == PipelineStageStatus.QUEUED) {
                changed |= stageStore.finishStage(
                        run.tenantId(),
                        run.id(),
                        attempt.id(),
                        run.fencingToken(),
                        PipelineStageStatus.CANCELLED,
                        null,
                        null,
                        "INSTANCE_FAILURE_LIMIT",
                        now);
            } else if (attempt == null) {
                changed |= stageStore.updateStageAggregate(
                        run.tenantId(),
                        child.id(),
                        PipelineStageStatus.CANCELLED,
                        null,
                        null,
                        "INSTANCE_FAILURE_LIMIT",
                        child.currentAttempt(),
                        null,
                        child.execution().lastFailureCode(),
                        child.execution().outputsJson(),
                        now,
                        now);
            }
        }
        if (changed) {
            cancellations.dispatch(runQueries.findRun(run.tenantId(), run.id()).orElse(run));
        }
        return changed;
    }
}
