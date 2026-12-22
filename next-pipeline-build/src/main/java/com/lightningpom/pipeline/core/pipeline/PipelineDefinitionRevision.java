package com.lightningpom.pipeline.core.pipeline;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** One immutable definition snapshot retained for audit, restore and explicit sub-pipeline calls. */
public record PipelineDefinitionRevision(
        UUID tenantId,
        UUID definitionId,
        int version,
        String definitionJson,
        String changeSummary,
        String createdBy,
        Instant createdAt) {

    public PipelineDefinitionRevision {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(definitionId, "definitionId");
        Objects.requireNonNull(definitionJson, "definitionJson");
        Objects.requireNonNull(createdBy, "createdBy");
        Objects.requireNonNull(createdAt, "createdAt");
        if (version < 1) {
            throw new IllegalArgumentException("revision version must be positive");
        }
        if (changeSummary != null && changeSummary.length() > 400) {
            throw new IllegalArgumentException("revision changeSummary is at most 400 characters");
        }
    }
}
