package com.lightningpom.core.pipeline;

import java.time.Instant;

/** Queue admission fields of one stage execution row. */
public record ExecutionAdmission(
        PipelineQueueState queueState,
        int priority,
        Instant queuedAt,
        Instant queueExpiresAt,
        String claimToken,
        Instant claimExpiresAt) {}
