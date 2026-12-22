package com.lightningpom.pipeline.core.pipeline;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** One idempotent manual stage retry request. */
public record PipelineStageRetryRequest(
        UUID id,
        UUID tenantId,
        UUID runId,
        UUID stageRunId,
        String instanceKey,
        String targetKey,
        String idempotencyKey,
        String requestSha256,
        Integer resultAttempt,
        Instant createdAt) {
    public PipelineStageRetryRequest {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(runId, "runId");
        Objects.requireNonNull(stageRunId, "stageRunId");
        Objects.requireNonNull(idempotencyKey, "idempotencyKey");
        Objects.requireNonNull(requestSha256, "requestSha256");
        Objects.requireNonNull(createdAt, "createdAt");
        instanceKey = instanceKey == null ? "" : instanceKey;
        targetKey = targetKey == null ? "" : targetKey;
    }
}
