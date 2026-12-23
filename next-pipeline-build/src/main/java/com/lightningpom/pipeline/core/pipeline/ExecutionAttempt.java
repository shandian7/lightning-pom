package com.lightningpom.pipeline.core.pipeline;

import java.time.Instant;
import java.util.UUID;

/** Attempt bookkeeping and the up/down links of one stage execution row. */
public record ExecutionAttempt(
        int maxAttempts,
        int currentAttempt,
        Instant nextRetryAt,
        String lastFailureCode,
        PipelineStageRowRole rowRole,
        UUID aggregateStageRunId,
        UUID parentStageRunId,
        UUID subRunId) {}
