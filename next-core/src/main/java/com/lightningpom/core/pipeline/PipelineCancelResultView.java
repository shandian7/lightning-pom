package com.lightningpom.core.pipeline;

import java.time.Instant;
import java.util.UUID;

public record PipelineCancelResultView(
        PipelineCancelOutcome outcome, UUID runId, PipelineRunStatus status, Instant cancelRequestedAt) {}
