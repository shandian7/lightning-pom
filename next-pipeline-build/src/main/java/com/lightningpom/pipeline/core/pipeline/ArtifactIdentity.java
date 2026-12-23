package com.lightningpom.pipeline.core.pipeline;

import java.util.UUID;

/** Identity and build coordinates of one stored artifact index row. */
public record ArtifactIdentity(
        UUID id,
        UUID tenantId,
        UUID runId,
        UUID stageRunId,
        UUID buildRunId,
        UUID configId,
        long buildNo,
        UUID runnerId,
        int attempt) {}
