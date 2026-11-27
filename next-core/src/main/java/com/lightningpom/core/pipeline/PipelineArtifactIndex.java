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
        Instant createdAt,
        int attempt) {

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
        if (attempt < 1) {
            throw new IllegalArgumentException("artifact attempt must be positive");
        }
    }

    public PipelineArtifactIndex(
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
        this(
                id,
                tenantId,
                runId,
                stageRunId,
                buildRunId,
                configId,
                buildNo,
                runnerId,
                artifactRoot,
                manifestPath,
                manifestSha256,
                fileCount,
                totalBytes,
                expiresAt,
                createdAt,
                1);
    }

    public PipelineArtifactStatus statusAt(Instant now) {
        return expiresAt != null && !now.isBefore(expiresAt)
                ? PipelineArtifactStatus.EXPIRED
                : PipelineArtifactStatus.AVAILABLE;
    }
}
