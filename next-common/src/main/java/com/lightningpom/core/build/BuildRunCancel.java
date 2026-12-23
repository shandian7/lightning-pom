package com.lightningpom.core.build;

import java.time.Instant;

/** Cancellation request, deadline and acknowledgement fields of one build run. */
public record BuildRunCancel(
        Instant cancelRequestedAt,
        Instant cancelDeadlineAt,
        String cancelAckToken,
        Instant cancelAckAt,
        String cancelAckResult) {}
