package com.lightningpom.core.pipeline;

import java.time.Instant;

/** The run's status, cancellation window, lifecycle instants and error fields. */
public record RunState(
        PipelineRunStatus status,
        Instant cancelRequestedAt,
        Instant cancelDeadlineAt,
        Instant startedAt,
        Instant endedAt,
        String errorCode,
        String errorMessage) {}
