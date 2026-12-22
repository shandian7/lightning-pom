package com.lightningpom.pipeline.core.pipeline;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** Immutable link between a RELEASE stage run and one successful upstream BUILD artifact root. */
public record PipelineStageUpstreamArtifact(
        UUID id,
        UUID tenantId,
        UUID runId,
        UUID stageRunId,
        UUID upstreamStageRunId,
        UUID artifactIndexId,
        Instant createdAt) {

    public PipelineStageUpstreamArtifact {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(runId, "runId");
        Objects.requireNonNull(stageRunId, "stageRunId");
        Objects.requireNonNull(upstreamStageRunId, "upstreamStageRunId");
        Objects.requireNonNull(artifactIndexId, "artifactIndexId");
        Objects.requireNonNull(createdAt, "createdAt");
    }
}
