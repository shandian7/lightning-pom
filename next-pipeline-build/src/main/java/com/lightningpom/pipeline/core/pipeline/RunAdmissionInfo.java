package com.lightningpom.pipeline.core.pipeline;

import java.time.Instant;

/** Queue admission fields of one run's execution metadata. */
public record RunAdmissionInfo(
        PipelineQueueState queueState,
        int priority,
        Instant queuedAt,
        Instant queueExpiresAt,
        Instant chainEnqueuedAt) {}
