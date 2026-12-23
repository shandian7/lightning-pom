package com.lightningpom.pipeline.core.pipeline;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** Actual notification delivery state, independent of the stage's submit outcome. */
public record PipelineNotificationDelivery(
        UUID id,
        UUID tenantId,
        UUID stageRunId,
        UUID channelId,
        Instant sendStartedAt,
        PipelineNotificationStatus status,
        int attempts,
        Instant nextAttemptAt,
        Instant lastAttemptAt,
        String lastError,
        Instant createdAt,
        Instant updatedAt) {

    public PipelineNotificationDelivery {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(stageRunId, "stageRunId");
        Objects.requireNonNull(channelId, "channelId");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(updatedAt, "updatedAt");
    }
}
