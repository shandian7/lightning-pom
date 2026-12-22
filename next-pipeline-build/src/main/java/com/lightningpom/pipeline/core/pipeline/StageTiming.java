package com.lightningpom.pipeline.core.pipeline;

import java.time.Instant;

/** Deadline, cancellation acknowledgement and lifecycle instants of one stage row. */
public record StageTiming(
        Instant timeoutDeadlineAt,
        Instant cancelRequestedAt,
        String cancelAckToken,
        Instant cancelAckAt,
        PipelineCancelResult cancelAckResult,
        Instant startedAt,
        Instant endedAt,
        Instant createdAt,
        Instant updatedAt) {}
