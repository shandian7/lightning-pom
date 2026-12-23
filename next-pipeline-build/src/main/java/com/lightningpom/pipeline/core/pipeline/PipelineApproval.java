package com.lightningpom.pipeline.core.pipeline;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** One approval request for one stage run. */
public record PipelineApproval(
        UUID id,
        UUID tenantId,
        UUID stageRunId,
        PipelineApprovalStatus status,
        Instant requestedAt,
        Instant deadlineAt,
        List<UUID> approverIds,
        Instant decidedAt,
        String decidedBy,
        String comment) {

    public PipelineApproval {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(stageRunId, "stageRunId");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(requestedAt, "requestedAt");
        Objects.requireNonNull(deadlineAt, "deadlineAt");
        approverIds = approverIds == null ? List.of() : List.copyOf(approverIds);
    }
}
