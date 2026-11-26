package com.lightningpom.core.pipeline;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** One BUILD artifact root; files remain described by the runner's manifest.txt. */
public record PipelineArtifactIndex(
        UUID id,
        UUID tenantId,
        UUID runId,
        UUID stageRunId,
        UUID buildRunId,
        UUID configId,
        long buildNo,
        UUID runnerId,
        String artifactRoot,
        String manifestPath,
        String manifestSha256,
        int fileCount,
        long totalBytes,
        Instant expiresAt,
        Instant createdAt) {

    public PipelineArtifactIndex {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(runId, "runId");
        Objects.requireNonNull(stageRunId, "stageRunId");
        Objects.requireNonNull(buildRunId, "buildRunId");
        Objects.requireNonNull(configId, "configId");
        Objects.requireNonNull(runnerId, "runnerId");
        Objects.requireNonNull(artifactRoot, "artifactRoot");
        Objects.requireNonNull(manifestPath, "manifestPath");
        Objects.requireNonNull(manifestSha256, "manifestSha256");
        Objects.requireNonNull(createdAt, "createdAt");
    }

    public PipelineArtifactStatus statusAt(Instant now) {
        return expiresAt != null && !now.isBefore(expiresAt)
                ? PipelineArtifactStatus.EXPIRED
                : PipelineArtifactStatus.AVAILABLE;
    }
}
