package com.lightningpom.pipeline.core.pipeline;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** Bounded, expiring result of one side-effect-free pipeline simulation. */
public record PipelineSimulation(
        UUID tenantId,
        UUID id,
        UUID definitionId,
        String requestJson,
        String resultJson,
        Instant createdAt,
        Instant expiresAt) {

    public PipelineSimulation {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(definitionId, "definitionId");
        Objects.requireNonNull(requestJson, "requestJson");
        Objects.requireNonNull(resultJson, "resultJson");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(expiresAt, "expiresAt");
    }
}
