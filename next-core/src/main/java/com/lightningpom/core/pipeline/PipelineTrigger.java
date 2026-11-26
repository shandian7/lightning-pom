package com.lightningpom.core.pipeline;

import com.lightningpom.core.asset.SealedSecret;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** A tenant-scoped cron or signed webhook trigger for one pipeline definition. */
public record PipelineTrigger(
        UUID id,
        UUID tenantId,
        UUID definitionId,
        PipelineTriggerKind kind,
        String cronExpression,
        String timezone,
        SealedSecret secret,
        boolean enabled,
        Instant nextFireAt,
        Instant lastFiredAt,
        Instant lastMissedAt,
        int minIntervalSeconds,
        String claimToken,
        Instant claimExpiresAt,
        Instant createdAt,
        Instant updatedAt) {

    public PipelineTrigger {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(definitionId, "definitionId");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(updatedAt, "updatedAt");
        if (minIntervalSeconds < 0 || minIntervalSeconds > 86400) {
            throw new IllegalArgumentException("minIntervalSeconds must be between 0 and 86400");
        }
    }
}
