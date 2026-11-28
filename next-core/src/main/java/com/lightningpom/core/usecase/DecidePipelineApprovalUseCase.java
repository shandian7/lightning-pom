package com.lightningpom.core.usecase;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.pipeline.ApprovalDeniedException;
import com.lightningpom.core.pipeline.ApprovalNotPendingException;
import com.lightningpom.core.pipeline.PipelineApproval;
import com.lightningpom.core.pipeline.PipelineApprovalStatus;
import com.lightningpom.core.pipeline.PipelineApprovalStore;
import com.lightningpom.core.pipeline.PipelineChainEnqueuer;
import com.lightningpom.core.pipeline.PipelineRun;
import com.lightningpom.core.pipeline.PipelineRunStatus;
import com.lightningpom.core.pipeline.PipelineStageRun;
import com.lightningpom.core.pipeline.PipelineStageStatus;
import com.lightningpom.core.pipeline.PipelineStore;
import com.lightningpom.core.pipeline.StageRefInvalidException;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

/** Human approval decisions and system expiry for paused pipeline gates. */
public final class DecidePipelineApprovalUseCase {

    public static final String APPROVE = "pipeline.approve";

    private final PipelineApprovalStore approvals;
    private final PipelineStore runs;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;
    private final Duration lease;
    private final PipelineChainEnqueuer chainEnqueuer;

    public DecidePipelineApprovalUseCase(
            PipelineApprovalStore approvals,
            PipelineStore runs,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            Duration lease) {
        this(approvals, runs, audit, unitOfWork, lease, null);
    }

    public DecidePipelineApprovalUseCase(
            PipelineApprovalStore approvals,
            PipelineStore runs,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            Duration lease,
            PipelineChainEnqueuer chainEnqueuer) {
        this.approvals = approvals;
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
        PipelineApproval prior = approvals.find(tenant.value(), stageRunId).orElse(null);
        if (prior != null && prior.status() != PipelineApprovalStatus.PENDING) {
            PipelineStageRun stage = runs.findStage(tenant.value(), stageRunId)
                    .orElseThrow(() -> new ApprovalNotPendingException("approval is not pending"));
            PipelineRun run = runs.findRun(tenant.value(), stage.runId())
                    .orElseThrow(() -> new ApprovalNotPendingException("approval run is not active"));
            if (!run.id().equals(runId)) {
                throw new ApprovalNotPendingException("approval is not pending for this run");
            }
            PipelineApprovalStatus expected =
                    approve ? PipelineApprovalStatus.APPROVED : PipelineApprovalStatus.REJECTED;
            if (prior.status() == expected && caller.id().equals(prior.decidedBy())) {
                return prior;
            }
            throw new ApprovalNotPendingException("approval was already decided");
        }
        Pending pending = pending(tenant, runId, stageRunId);
        if (now.isAfter(pending.approval().deadlineAt())) {
            throw new ApprovalNotPendingException("approval deadline has passed");
        }
        if (!pending.approval().approverIds().contains(caller.userId())) {
            throw new ApprovalDeniedException("the signed-in operator is not a configured approver");
        }
        return apply(
                pending,
                approve ? PipelineApprovalStatus.APPROVED : PipelineApprovalStatus.REJECTED,
                caller.id(),
                comment,
                now);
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
        return apply(pending, PipelineApprovalStatus.TIMED_OUT, "system:pipeline-approval", null, now);
    }

    private Pending pending(TenantId tenant, UUID runId, UUID stageRunId) {
        PipelineStageRun stage = runs.findStage(tenant.value(), stageRunId)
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

    private PipelineApproval apply(
            Pending pending, PipelineApprovalStatus decision, String decidedBy, String comment, Instant now) {
        PipelineRun run = pending.run();
        PipelineStageRun stage = pending.stage();
        boolean approved = decision == PipelineApprovalStatus.APPROVED;
        String reason = switch (decision) {
            case APPROVED -> null;
            case REJECTED -> "APPROVAL_REJECTED";
            case TIMED_OUT -> "APPROVAL_TIMEOUT";
            case PENDING -> throw new IllegalArgumentException("an approval decision cannot be PENDING");
        };
        unitOfWork.run(() -> {
            if (!approvals.decide(
                    run.tenantId(),
                    stage.id(),
                    PipelineApprovalStatus.PENDING,
                    decision,
                    decidedBy,
                    comment,
                    now,
                    run.fencingToken())) {
                throw new ApprovalNotPendingException("approval was already decided");
            }
            if (!runs.finishStage(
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
            boolean pipelineBarrier = run.status() == PipelineRunStatus.PAUSED;
            boolean advanced;
            boolean terminal = false;
            if (run.execution().definitionFormatVersion() == 2) {
                advanced = !pipelineBarrier
                        || runs.resumeRun(run.tenantId(), run.id(), run.fencingToken(), now.plus(lease), now);
            } else {
                advanced = !pipelineBarrier
                        || (approved
                                ? runs.resumeRun(run.tenantId(), run.id(), run.fencingToken(), now.plus(lease), now)
                                : (terminal = runs.finishRun(
                                        run.tenantId(),
                                        run.id(),
                                        run.fencingToken(),
                                        PipelineRunStatus.FAILED,
                                        reason,
                                        reason,
                                        now)));
            }
            if (!advanced) {
                throw new ApprovalNotPendingException("approval run left its paused state");
            }
            if (terminal && chainEnqueuer != null) {
                chainEnqueuer.enqueue(run.tenantId(), run.id(), now);
            }
            audit.append(AuditEvent.of(
                    TenantId.parse(run.tenantId().toString()),
                    decidedBy,
                    APPROVE,
                    AuditTargets.PIPELINE_RUN + run.id(),
                    AuditDetails.of(
                            "runId", run.id().toString(),
                            "stageRunId", stage.id().toString(),
                            "attempt", stage.attempt(),
                            "runNo", run.runNo(),
                            "result", decision.name()),
                    now));
            return null;
        });
        return approvals.find(run.tenantId(), stage.id()).orElseThrow();
    }

    private record Pending(PipelineRun run, PipelineStageRun stage, PipelineApproval approval) {}
}
