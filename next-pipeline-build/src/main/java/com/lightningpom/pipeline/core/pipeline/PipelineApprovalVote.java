package com.lightningpom.pipeline.core.pipeline;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** One immutable vote cast by one configured pipeline approver. */
public record PipelineApprovalVote(
        UUID tenantId, UUID approvalId, UUID approverId, Decision decision, String comment, Instant decidedAt) {
    public PipelineApprovalVote {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(approvalId, "approvalId");
        Objects.requireNonNull(approverId, "approverId");
        Objects.requireNonNull(decision, "decision");
        Objects.requireNonNull(decidedAt, "decidedAt");
        if (comment != null && comment.length() > 512) {
            throw new IllegalArgumentException("approval vote comment is at most 512 characters");
        }
    }

    public enum Decision {
        APPROVE,
        REJECT
    }
}
