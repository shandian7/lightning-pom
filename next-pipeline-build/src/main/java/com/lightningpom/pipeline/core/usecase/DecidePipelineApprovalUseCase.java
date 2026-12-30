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
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.pipeline.PipelineRunStatus;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.pipeline.core.pipeline.ApprovalDeniedException;
import com.lightningpom.pipeline.core.pipeline.ApprovalNotPendingException;
import com.lightningpom.pipeline.core.pipeline.PipelineApproval;
import com.lightningpom.pipeline.core.pipeline.PipelineApprovalStatus;
import com.lightningpom.pipeline.core.pipeline.PipelineApprovalStore;
import com.lightningpom.pipeline.core.pipeline.PipelineApprovalVote;
import com.lightningpom.pipeline.core.pipeline.PipelineChainEnqueuer;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineRunStore;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineStageStatus;
import com.lightningpom.pipeline.core.pipeline.PipelineStageStore;
import com.lightningpom.pipeline.core.pipeline.StageRefInvalidException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

/** Human approval votes, quorum decisions and system expiry for pipeline gates. */
public final class DecidePipelineApprovalUseCase {

    public static final String APPROVE = "pipeline.approve";

    private final PipelineApprovalStore approvals;
    private final PipelineStageStore stages;
    private final PipelineRunStore runs;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;
    private final Duration lease;
    private final PipelineChainEnqueuer chainEnqueuer;

    public DecidePipelineApprovalUseCase(
            PipelineApprovalStore approvals,
            PipelineStageStore stages,
            PipelineRunStore runs,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            Duration lease) {
        this(approvals, stages, runs, audit, unitOfWork, lease, null);
    }

    public DecidePipelineApprovalUseCase(
            PipelineApprovalStore approvals,
            PipelineStageStore stages,
            PipelineRunStore runs,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            Duration lease,
            PipelineChainEnqueuer chainEnqueuer) {
        this.approvals = approvals;
        this.stages = stages;
        this.runs = runs;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
        this.lease = lease == null || lease.isNegative() || lease.isZero() ? Duration.ofSeconds(90) : lease;
        this.chainEnqueuer = chainEnqueuer;
    }

    public PipelineApproval decide(
            Principal caller,
            TenantId tenant,
            UUID runId,
            UUID stageRunId,
            boolean approve,
            String comment,
            Instant now) {
        RoleBasedAuthorizer.require(caller, Action.APPROVE_PIPELINES, tenant);
        if (comment != null && comment.length() > 512) {
            throw new StageRefInvalidException("approval comment is at most 512 characters");
        }
        PipelineApproval approval = requireApproval(tenant, runId, stageRunId);
        if (!approval.approverIds().contains(caller.userId())) {
            throw new ApprovalDeniedException("the signed-in operator is not a configured approver");
        }
        PipelineApprovalVote.Decision voteDecision =
                approve ? PipelineApprovalVote.Decision.APPROVE : PipelineApprovalVote.Decision.REJECT;
        Optional<PipelineApprovalVote> priorVote = approvals.findVote(tenant.value(), approval.id(), caller.userId());
        if (priorVote.isPresent()) {
            if (priorVote.get().decision() != voteDecision) {
                throw new ApprovalNotPendingException("this approver already cast a different vote");
            }
            return approval;
        }
        if (approval.status() != PipelineApprovalStatus.PENDING) {
            return appendLateVote(approval, caller.userId(), voteDecision, comment, now);
        }
        Pending pending = pending(tenant, runId, stageRunId);
        if (now.isAfter(pending.approval().deadlineAt())) {
            throw new ApprovalNotPendingException("approval deadline has passed");
        }
        return castVote(pending, caller.userId(), voteDecision, comment, now);
    }

    public PipelineApproval decideByApprovalId(
            Principal caller,
            TenantId tenant,
            UUID runId,
            UUID approvalId,
            boolean approve,
            String comment,
            Instant now) {
        PipelineApproval approval = approvals
                .findById(tenant.value(), approvalId)
                .orElseThrow(() -> new ApprovalNotPendingException("approval is not pending"));
        return decide(caller, tenant, runId, approval.stageRunId(), approve, comment, now);
    }

    public PipelineApproval expire(TenantId tenant, UUID stageRunId, Instant now) {
        Pending pending = pending(tenant, null, stageRunId);
        if (now.isBefore(pending.approval().deadlineAt())) {
            throw new ApprovalNotPendingException("approval has not reached its deadline");
        }
        AtomicReference<PipelineApproval> result = new AtomicReference<>();
        unitOfWork.run(() -> {
            if (!finalize(pending, PipelineApprovalStatus.TIMED_OUT, "system:pipeline-approval", null, now)) {
                throw new ApprovalNotPendingException("approval was already decided");
            }
            PipelineApproval approval =
                    approvals.find(tenant.value(), stageRunId).orElseThrow();
            result.set(approval);
            audit.append(auditEvent(
                    pending.run(), pending.stage(), approval, "system:pipeline-approval", "TIMED_OUT", 1, now));
            return null;
        });
        return result.get();
    }

    private PipelineApproval requireApproval(TenantId tenant, UUID runId, UUID stageRunId) {
        PipelineStageRun stage = stages.findStage(tenant.value(), stageRunId)
                .orElseThrow(() -> new ApprovalNotPendingException("approval is not pending"));
        PipelineRun run = runs.findRun(tenant.value(), stage.runId())
                .orElseThrow(() -> new ApprovalNotPendingException("approval run is not active"));
        if (!run.id().equals(runId)) {
            throw new ApprovalNotPendingException("approval is not pending for this run");
        }
        return approvals
                .find(tenant.value(), stageRunId)
                .orElseThrow(() -> new ApprovalNotPendingException("approval is not pending"));
    }

    private Pending pending(TenantId tenant, UUID runId, UUID stageRunId) {
        PipelineStageRun stage = stages.findStage(tenant.value(), stageRunId)
                .filter(found -> found.status() == PipelineStageStatus.WAITING_APPROVAL)
                .orElseThrow(() -> new ApprovalNotPendingException("approval is not pending"));
        PipelineRun run = runs.findRun(tenant.value(), stage.runId())
                .filter(found ->
                        found.status() == PipelineRunStatus.PAUSED || found.status() == PipelineRunStatus.RUNNING)
                .orElseThrow(() -> new ApprovalNotPendingException("approval run is not active"));
        if (runId != null && !run.id().equals(runId)) {
            throw new ApprovalNotPendingException("approval is not pending for this run");
        }
        PipelineApproval approval = approvals
                .find(tenant.value(), stageRunId)
                .filter(found -> found.status() == PipelineApprovalStatus.PENDING)
                .orElseThrow(() -> new ApprovalNotPendingException("approval is not pending"));
        return new Pending(run, stage, approval);
    }

    private PipelineApproval castVote(
            Pending pending, UUID approverId, PipelineApprovalVote.Decision decision, String comment, Instant now) {
        PipelineApprovalVote vote = new PipelineApprovalVote(
                pending.run().tenantId(), pending.approval().id(), approverId, decision, comment, now);
        int quorum = quorum(pending.stage());
        AtomicReference<PipelineApproval> result = new AtomicReference<>();
        unitOfWork.run(() -> {
            PipelineApproval current = approvals
                    .find(pending.run().tenantId(), pending.stage().id())
                    .orElseThrow(() -> new ApprovalNotPendingException("approval was already decided"));
            if (current.status() != PipelineApprovalStatus.PENDING) {
                if (!approvals.castVote(vote)) {
                    throw new ApprovalNotPendingException("this approver already voted");
                }
                result.set(current);
                audit.append(auditEvent(
                        pending.run(), pending.stage(), current, approverId.toString(), decision.name(), quorum, now));
                return null;
            }
            if (!approvals.castVote(vote)) {
                throw new ApprovalNotPendingException("this approver already voted");
            }
            List<PipelineApprovalVote> votes = approvals.votes(pending.run().tenantId(), current.id());
            PipelineApprovalStatus terminal = terminalStatus(votes, quorum);
            if (terminal != null && !finalize(pending, terminal, approverId.toString(), comment, now)) {
                current = approvals
                        .find(pending.run().tenantId(), pending.stage().id())
                        .orElseThrow(() -> new ApprovalNotPendingException("approval was already decided"));
                if (current.status() == PipelineApprovalStatus.PENDING) {
                    throw new ApprovalNotPendingException("approval decision lost its fencing token");
                }
            } else if (terminal != null) {
                current = approvals
                        .find(pending.run().tenantId(), pending.stage().id())
                        .orElseThrow(() -> new ApprovalNotPendingException("approval was already decided"));
            }
            result.set(current);
            audit.append(auditEvent(
                    pending.run(), pending.stage(), current, approverId.toString(), decision.name(), quorum, now));
            return null;
        });
        return result.get();
    }

    private PipelineApproval appendLateVote(
            PipelineApproval approval,
            UUID approverId,
            PipelineApprovalVote.Decision decision,
            String comment,
            Instant now) {
        PipelineStageRun stage = stages.findStage(approval.tenantId(), approval.stageRunId())
                .orElseThrow(() -> new ApprovalNotPendingException("approval stage is missing"));
        PipelineRun run = runs.findRun(approval.tenantId(), stage.runId())
                .orElseThrow(() -> new ApprovalNotPendingException("approval run is missing"));
        PipelineApprovalVote vote =
                new PipelineApprovalVote(approval.tenantId(), approval.id(), approverId, decision, comment, now);
        int quorum = quorum(stage);
        unitOfWork.run(() -> {
            if (!approvals.castVote(vote)) {
                throw new ApprovalNotPendingException("this approver already voted");
            }
            audit.append(auditEvent(run, stage, approval, approverId.toString(), decision.name(), quorum, now));
            return null;
        });
        return approval;
    }

    private int quorum(PipelineStageRun stage) {
        PipelineStageSnapshot definition = stages.stageSnapshot(stage.tenantId(), stage.runId(), stage.stageKey());
        return definition != null && definition.orchestration().approval() != null
                ? definition.orchestration().approval().quorum()
                : 1;
    }

    private static PipelineApprovalStatus terminalStatus(List<PipelineApprovalVote> votes, int quorum) {
        if (votes.stream().anyMatch(vote -> vote.decision() == PipelineApprovalVote.Decision.REJECT)) {
            return PipelineApprovalStatus.REJECTED;
        }
        long approvals = votes.stream()
                .filter(vote -> vote.decision() == PipelineApprovalVote.Decision.APPROVE)
                .count();
        return approvals >= quorum ? PipelineApprovalStatus.APPROVED : null;
    }

    private boolean finalize(
            Pending pending, PipelineApprovalStatus decision, String decidedBy, String comment, Instant now) {
        PipelineRun run = pending.run();
        PipelineStageRun stage = pending.stage();
        boolean approved = decision == PipelineApprovalStatus.APPROVED;
        String reason = decisionReason(decision);
        if (!approvals.decide(
                run.tenantId(),
                stage.id(),
                PipelineApprovalStatus.PENDING,
                decision,
                decidedBy,
                comment,
                now,
                run.fencingToken())) {
            return false;
        }
        if (!stages.finishStage(
                run.tenantId(),
                run.id(),
                stage.id(),
                run.fencingToken(),
                approved ? PipelineStageStatus.SUCCEEDED : PipelineStageStatus.FAILED,
                reason,
                reason,
                reason,
                now)) {
            throw new ApprovalNotPendingException("approval stage left its waiting state");
        }
        RunAdvancement advancement = advanceRun(run, approved, reason, now);
        if (!advancement.advanced()) {
            throw new ApprovalNotPendingException("approval run left its paused state");
        }
        if (advancement.terminal() && chainEnqueuer != null) {
            chainEnqueuer.enqueue(run.tenantId(), run.id(), now);
        }
        return true;
    }

    private static String decisionReason(PipelineApprovalStatus decision) {
        return switch (decision) {
            case APPROVED -> null;
            case REJECTED -> "APPROVAL_REJECTED";
            case TIMED_OUT -> "APPROVAL_TIMEOUT";
            case PENDING -> throw new IllegalArgumentException("an approval decision cannot be PENDING");
        };
    }

    /**
     * Resumes or finishes the run behind a decided gate. A v2 run always resumes unless it never paused; a
     * legacy run only resumes on approval and finishes as failed otherwise, reporting that terminal outcome
     * so the caller can enqueue the follow-up chain.
     */
    private RunAdvancement advanceRun(PipelineRun run, boolean approved, String reason, Instant now) {
        boolean pipelineBarrier = run.status() == PipelineRunStatus.PAUSED;
        boolean advanced;
        boolean terminal = false;
        if (run.execution().definitionFormatVersion() == 2) {
            advanced = !pipelineBarrier
                    || runs.resumeRun(run.tenantId(), run.id(), run.fencingToken(), now.plus(lease), now);
        } else if (!pipelineBarrier) {
            advanced = true;
        } else if (approved) {
            advanced = runs.resumeRun(run.tenantId(), run.id(), run.fencingToken(), now.plus(lease), now);
        } else {
            terminal = runs.finishRun(
                    run.tenantId(), run.id(), run.fencingToken(), PipelineRunStatus.FAILED, reason, reason, now);
            advanced = terminal;
        }
        return new RunAdvancement(advanced, terminal);
    }

    private record RunAdvancement(boolean advanced, boolean terminal) {}

    private static AuditEvent auditEvent(
            PipelineRun run,
            PipelineStageRun stage,
            PipelineApproval approval,
            String actor,
            String vote,
            int quorum,
            Instant now) {
        return AuditEvent.of(
                TenantId.parse(run.tenantId().toString()),
                actor,
                APPROVE,
                AuditTargets.PIPELINE_RUN + run.id(),
                AuditDetails.of(
                        "runId", run.id().toString(),
                        "stageRunId", stage.id().toString(),
                        "attempt", stage.attempt(),
                        "runNo", run.runNo(),
                        "status", vote,
                        "count", quorum,
                        "result", approval.status().name()),
                now);
    }

    private record Pending(PipelineRun run, PipelineStageRun stage, PipelineApproval approval) {}
}
