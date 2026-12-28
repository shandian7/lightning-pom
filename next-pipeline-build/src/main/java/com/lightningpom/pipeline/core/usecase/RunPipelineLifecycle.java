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

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.pipeline.PipelineConflictException;
import com.lightningpom.core.pipeline.PipelineNotFoundException;
import com.lightningpom.core.pipeline.PipelineRunStatus;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Principal;
import com.lightningpom.pipeline.core.pipeline.PipelineCancelNotAllowedException;
import com.lightningpom.pipeline.core.pipeline.PipelineCancelOutcome;
import com.lightningpom.pipeline.core.pipeline.PipelineCancelResultView;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineRunStore;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageStatus;
import com.lightningpom.pipeline.core.pipeline.PipelineStageStore;
import com.lightningpom.pipeline.core.pipeline.StageRefInvalidException;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** The pause/resume/cancel lifecycle of {@link RunPipelineUseCase}, including their audit and unit-of-work shape. */
final class RunPipelineLifecycle {

    @FunctionalInterface
    interface AuditSink {
        void record(Principal caller, TenantId tenant, String action, String target, String detail, Instant now);
    }

    private final PipelineRunStore runs;
    private final PipelineStageStore stages;
    private final UnitOfWork unitOfWork;
    private final RunPipelineCancellations cancellations;
    private final Duration queueLease;
    private final Duration cancelAckTimeout;
    private final AuditSink audit;

    RunPipelineLifecycle(
            PipelineRunStore runs,
            PipelineStageStore stages,
            UnitOfWork unitOfWork,
            RunPipelineCancellations cancellations,
            Duration queueLease,
            Duration cancelAckTimeout,
            AuditSink audit) {
        this.runs = runs;
        this.stages = stages;
        this.unitOfWork = unitOfWork;
        this.cancellations = cancellations;
        this.queueLease = queueLease;
        this.cancelAckTimeout = cancelAckTimeout;
        this.audit = audit;
    }

    PipelineRun pause(Principal caller, TenantId tenant, UUID runId, String reason, Instant now) {
        PipelineRun run = requireRun(tenant, runId);
        if (run.status() != PipelineRunStatus.RUNNING) {
            throw new PipelineConflictException("only a running pipeline can be paused", null);
        }
        if (reason != null && reason.length() > 512) {
            throw new StageRefInvalidException("pause reason is at most 512 characters");
        }
        String detail = reason == null || reason.isBlank() ? "manual pause" : reason;
        unitOfWork.run(() -> {
            if (!runs.pauseRun(tenant.value(), runId, run.fencingToken(), now)) {
                throw new PipelineConflictException("pipeline left its running state", null);
            }
            audit.record(
                    caller,
                    tenant,
                    RunPipelineUseCase.PAUSE,
                    AuditTargets.PIPELINE_RUN + runId,
                    AuditDetails.of("runId", runId.toString(), "runNo", run.runNo(), "reason", detail),
                    now);
            return null;
        });
        return requireRun(tenant, runId);
    }

    PipelineRun resume(Principal caller, TenantId tenant, UUID runId, Instant now) {
        PipelineRun run = requireRun(tenant, runId);
        if (run.status() != PipelineRunStatus.PAUSED) {
            throw new PipelineConflictException("only a paused pipeline can be resumed", null);
        }
        if (stages.stages(tenant.value(), runId).stream()
                .anyMatch(stage -> stage.status() == PipelineStageStatus.WAITING_APPROVAL)) {
            throw new PipelineConflictException("an approval barrier cannot be bypassed", null);
        }
        unitOfWork.run(() -> {
            if (!runs.resumeRun(tenant.value(), runId, run.fencingToken(), now.plus(queueLease), now)) {
                throw new PipelineConflictException("pipeline left its paused state", null);
            }
            audit.record(
                    caller,
                    tenant,
                    RunPipelineUseCase.RESUME,
                    AuditTargets.PIPELINE_RUN + runId,
                    AuditDetails.of("runId", runId.toString(), "runNo", run.runNo()),
                    now);
            return null;
        });
        return requireRun(tenant, runId);
    }

    PipelineCancelResultView cancel(Principal caller, TenantId tenant, UUID runId, Instant now) {
        PipelineRun run = requireRun(tenant, runId);
        if (run.status() == PipelineRunStatus.SUCCEEDED
                || run.status() == PipelineRunStatus.FAILED
                || run.status() == PipelineRunStatus.PARTIAL) {
            throw new PipelineCancelNotAllowedException("run is not cancellable");
        }
        if (run.status() == PipelineRunStatus.CANCELLED || run.status() == PipelineRunStatus.ABNORMAL) {
            return new PipelineCancelResultView(PipelineCancelOutcome.ALREADY_TERMINAL, run.id(), run.status(), null);
        }
        if (run.cancelRequestedAt() != null) {
            return new PipelineCancelResultView(
                    PipelineCancelOutcome.CANCELLING, run.id(), run.status(), run.cancelRequestedAt());
        }
        if (run.status() != PipelineRunStatus.QUEUED
                && run.status() != PipelineRunStatus.RUNNING
                && run.status() != PipelineRunStatus.PAUSED) {
            throw new PipelineCancelNotAllowedException("run is not cancellable");
        }
        unitOfWork.run(() -> {
            if (!runs.requestRunCancel(tenant.value(), runId, now.plus(cancelAckTimeout), now)) {
                throw new PipelineConflictException("run already left an active state", null);
            }
            Set<RunPipelineCancellations.RunRef> visited = new HashSet<>();
            visited.add(new RunPipelineCancellations.RunRef(tenant.value(), runId));
            cancellations.requestCancellationTree(tenant.value(), run, now, visited);
            List<PipelineStageRun> rows = stages.stages(tenant.value(), runId);
            PipelineStageRun activeStage = rows.stream()
                    .filter(stage -> stage.status() == PipelineStageStatus.RUNNING)
                    .findFirst()
                    .orElse(null);
            audit.record(
                    caller,
                    tenant,
                    RunPipelineUseCase.CANCEL,
                    AuditTargets.PIPELINE_RUN + runId,
                    RunPipelineCancellations.cancelAuditDetail(run, activeStage),
                    now);
            return null;
        });
        PipelineRun current = requireRun(tenant, runId);
        return new PipelineCancelResultView(
                PipelineCancelOutcome.ACCEPTED, current.id(), current.status(), current.cancelRequestedAt());
    }

    private PipelineRun requireRun(TenantId tenant, UUID id) {
        return runs.findRun(tenant.value(), id)
                .orElseThrow(() -> new PipelineNotFoundException("pipeline run " + id + " not found"));
    }
}
