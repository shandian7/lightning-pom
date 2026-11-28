package com.lightningpom.core.pipeline;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** Durable outbox event for one upstream run and one chain edge. */
public record PipelineChainEvent(
        UUID tenantId,
        UUID id,
        UUID chainTriggerId,
        UUID upstreamDefinitionId,
        UUID downstreamDefinitionId,
        UUID upstreamRunId,
        PipelineRunStatus upstreamStatus,
        PipelineChainTrigger.OnStatus onStatus,
        State state,
        String reason,
        UUID downstreamRunId,
        int attempts,
        Instant nextAttemptAt,
        String claimToken,
        Instant claimExpiresAt,
        Instant createdAt,
        Instant updatedAt) {

    public enum State {
        PENDING,
        CLAIMED,
        STARTED,
        SKIPPED,
        FAILED,
        EXPIRED
    }

    public PipelineChainEvent {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(chainTriggerId, "chainTriggerId");
        Objects.requireNonNull(upstreamDefinitionId, "upstreamDefinitionId");
        Objects.requireNonNull(downstreamDefinitionId, "downstreamDefinitionId");
        Objects.requireNonNull(upstreamRunId, "upstreamRunId");
        Objects.requireNonNull(upstreamStatus, "upstreamStatus");
        Objects.requireNonNull(onStatus, "onStatus");
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(updatedAt, "updatedAt");
        if (attempts < 0) {
            throw new IllegalArgumentException("attempts must be non-negative");
        }
        if (reason != null && reason.length() > 64) {
            throw new IllegalArgumentException("chain event reason exceeds 64 characters");
        }
    }
}
