package com.lightningpom.pipeline.core.pipeline;

import java.util.UUID;

/** Accepted manual retry for one aggregate stage or instance. */
public record PipelineStageRetryAccepted(UUID runId, UUID stageRunId, int attempt) {}
