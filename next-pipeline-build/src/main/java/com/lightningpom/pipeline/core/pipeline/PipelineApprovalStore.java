package com.lightningpom.pipeline.core.pipeline;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Tenant-scoped approval request persistence. */
public interface PipelineApprovalStore {

    Optional<PipelineApproval> find(UUID tenantId, UUID stageRunId);

    Optional<PipelineApproval> findById(UUID tenantId, UUID approvalId);

    List<PipelineApproval> due(Instant now, int limit);

    void create(PipelineApproval approval, long runToken);

    List<PipelineApprovalVote> votes(UUID tenantId, UUID approvalId);

    Optional<PipelineApprovalVote> findVote(UUID tenantId, UUID approvalId, UUID approverId);

    boolean castVote(PipelineApprovalVote vote);

    boolean decide(
            UUID tenantId,
            UUID stageRunId,
            PipelineApprovalStatus expected,
            PipelineApprovalStatus decision,
            String decidedBy,
            String comment,
            Instant now,
            long runToken);
}
