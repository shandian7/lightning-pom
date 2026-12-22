package com.lightningpom.pipeline.core.pipeline;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** Durable asynchronous child-run completion event. */
public record PipelineSubRunEvent(
        UUID tenantId,
        UUID id,
        UUID parentRunId,
        UUID parentStageRunId,
        UUID subRunId,
        State state,
        String payloadJson,
        String claimToken,
        Instant claimExpiresAt,
        Instant appliedAt,
        Instant createdAt) {

    public enum State {
        PENDING,
        CLAIMED,
        APPLIED,
        FAILED
    }

    public PipelineSubRunEvent {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(parentRunId, "parentRunId");
        Objects.requireNonNull(parentStageRunId, "parentStageRunId");
        Objects.requireNonNull(subRunId, "subRunId");
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(createdAt, "createdAt");
        payloadJson = payloadJson == null ? "{}" : payloadJson;
    }
}
