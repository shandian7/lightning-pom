package com.lightningpom.pipeline.core.pipeline;

import com.lightningpom.core.pipeline.PipelineRunStatus;
import java.time.Instant;
import java.util.UUID;

public record PipelineCancelResultView(
        PipelineCancelOutcome outcome, UUID runId, PipelineRunStatus status, Instant cancelRequestedAt) {}
