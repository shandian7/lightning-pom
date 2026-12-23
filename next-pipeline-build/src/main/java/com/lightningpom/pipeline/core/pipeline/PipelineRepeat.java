package com.lightningpom.pipeline.core.pipeline;

/** Bounded FOR_EACH or WHILE repetition for one v2 stage body. */
public record PipelineRepeat(
        Mode mode,
        String items,
        String when,
        String breakWhen,
        int maxIterations,
        int maxParallel,
        String collect,
        PipelineMatrix.FailureMode failureMode,
        Integer maxFailures) {

    public enum Mode {
        FOR_EACH,
        WHILE
    }

    public PipelineRepeat {
        mode = mode == null ? Mode.FOR_EACH : mode;
        maxIterations = maxIterations <= 0 ? 1 : maxIterations;
        maxParallel = maxParallel <= 0 ? 1 : maxParallel;
        failureMode = failureMode == null ? PipelineMatrix.FailureMode.ALL : failureMode;
    }
}
