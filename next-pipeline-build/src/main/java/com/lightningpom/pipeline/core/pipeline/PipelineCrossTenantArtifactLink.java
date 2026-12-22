package com.lightningpom.pipeline.core.pipeline;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** Immutable reference from a parent stage to an artifact owned by a cross-tenant child run. */
public record PipelineCrossTenantArtifactLink(
        UUID id,
        UUID runLinkId,
        UUID parentTenantId,
        UUID parentRunId,
        UUID parentStageRunId,
        UUID childTenantId,
        UUID childRunId,
        UUID childStageRunId,
        UUID artifactIndexId,
        Instant createdAt) {

    public PipelineCrossTenantArtifactLink {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(runLinkId, "runLinkId");
        Objects.requireNonNull(parentTenantId, "parentTenantId");
        Objects.requireNonNull(parentRunId, "parentRunId");
        Objects.requireNonNull(parentStageRunId, "parentStageRunId");
        Objects.requireNonNull(childTenantId, "childTenantId");
        Objects.requireNonNull(childRunId, "childRunId");
        Objects.requireNonNull(childStageRunId, "childStageRunId");
        Objects.requireNonNull(artifactIndexId, "artifactIndexId");
        Objects.requireNonNull(createdAt, "createdAt");
        if (parentTenantId.equals(childTenantId)) {
            throw new IllegalArgumentException("a cross-tenant artifact link must span two tenants");
        }
    }
}
