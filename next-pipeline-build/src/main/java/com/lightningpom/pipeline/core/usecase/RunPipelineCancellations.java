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
package com.lightningpom.pipeline.core.usecase;

import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.pipeline.PipelineStageKind;
import com.lightningpom.pipeline.core.pipeline.PipelineChildRunResolver;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineRunStore;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineStageStatus;
import com.lightningpom.pipeline.core.pipeline.PipelineTargetKind;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;

/** The cancellation fan-out of {@link RunPipelineUseCase}: child runs, stage rows and the audit detail. */
final class RunPipelineCancellations {

    private final PipelineRunStore runs;
    private final com.lightningpom.pipeline.core.pipeline.PipelineStageStore stages;
    private final PipelineChildRunResolver childRuns;
    private final Duration cancelAckTimeout;

    RunPipelineCancellations(
            PipelineRunStore runs,
            com.lightningpom.pipeline.core.pipeline.PipelineStageStore stages,
            PipelineChildRunResolver childRuns,
            Duration cancelAckTimeout) {
        this.runs = runs;
        this.stages = stages;
        this.childRuns = childRuns;
        this.cancelAckTimeout = cancelAckTimeout;
    }

    void requestCancellationTree(UUID tenantId, PipelineRun run, Instant now, Set<RunRef> visited) {
        if (run.execution().callDepth() > 8) {
            return;
        }
        for (PipelineStageRun stage : stages.stages(tenantId, run.id())) {
            requestStageCancellation(tenantId, run, stage, now);
            cancelChildRun(tenantId, run, stage, now, visited);
        }
    }

    /** Cancels the runnable work a stage row represents; a stage with nothing to stop is left untouched. */
    private void requestStageCancellation(UUID tenantId, PipelineRun run, PipelineStageRun stage, Instant now) {
        if (stage.status() == PipelineStageStatus.RUNNING
                && (stage.buildRunId() != null
                        || stage.commandRunId() != null
                        || stage.releaseBatchId() != null
                        || stage.targetKind() == PipelineTargetKind.RUNNER
                        || stage.targetKind() == PipelineTargetKind.CHANNEL)) {
            stages.requestStageCancel(tenantId, stage.id(), UUID.randomUUID().toString(), now);
        } else if (stage.status() == PipelineStageStatus.QUEUED
                || stage.status() == PipelineStageStatus.WAITING_APPROVAL) {
            stages.finishStage(
                    tenantId,
                    run.id(),
                    stage.id(),
                    run.fencingToken(),
                    PipelineStageStatus.CANCELLED,
                    null,
                    null,
                    "CANCELLED_BEFORE_START",
                    now);
        }
    }

    /** Walks one stage's child-run reference, then recurses into a child that opted into cancellation. */
    private void cancelChildRun(
            UUID tenantId, PipelineRun run, PipelineStageRun stage, Instant now, Set<RunRef> visited) {
        PipelineChildRunResolver.ChildRun childRef = resolveChildRef(tenantId, run, stage);
        if (childRef == null || !visited.add(new RunRef(childRef.tenantId(), childRef.runId()))) {
            return;
        }
        PipelineStageSnapshot definition = stages.stageSnapshot(tenantId, run.id(), stage.stageKey());
        if (definition == null
                || definition.kind() != PipelineStageKind.PIPELINE
                || definition.orchestration().pipeline() == null
                || !definition.orchestration().pipeline().cancelChildren()) {
            return;
        }
        PipelineRun child = runs.findRun(childRef.tenantId(), childRef.runId()).orElse(null);
        if (child != null && child.cancelRequestedAt() == null) {
            runs.requestRunCancel(childRef.tenantId(), childRef.runId(), now.plus(cancelAckTimeout), now);
            requestCancellationTree(childRef.tenantId(), child, now, visited);
        }
    }

    private PipelineChildRunResolver.ChildRun resolveChildRef(UUID tenantId, PipelineRun run, PipelineStageRun stage) {
        if (childRuns != null) {
            return childRuns
                    .resolve(tenantId, run.id(), stage.id(), stage.execution().subRunId())
                    .orElse(null);
        }
        return stage.execution().subRunId() == null
                ? null
                : new PipelineChildRunResolver.ChildRun(
                        tenantId, stage.execution().subRunId(), false, null);
    }

    static String cancelAuditDetail(PipelineRun run, PipelineStageRun activeStage) {
        return activeStage == null
                ? AuditDetails.of("runId", run.id().toString(), "runNo", run.runNo())
                : AuditDetails.of(
                        "runId", run.id().toString(),
                        "runNo", run.runNo(),
                        "stageRunId", activeStage.id().toString(),
                        "attempt", activeStage.attempt());
    }

    record RunRef(UUID tenantId, UUID runId) {}
}
