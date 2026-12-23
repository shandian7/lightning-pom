package com.lightningpom.pipeline.core.pipeline;

public record PipelineStartResult(PipelineRun run, boolean replayed) {}
