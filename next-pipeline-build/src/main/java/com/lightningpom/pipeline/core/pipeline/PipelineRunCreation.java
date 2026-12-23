package com.lightningpom.pipeline.core.pipeline;

/** Result of the transactional run-number allocation and insert. */
public record PipelineRunCreation(PipelineRun run, boolean replayed) {
    public PipelineRunCreation {
        if (run == null) {
            throw new IllegalArgumentException("pipeline run is required");
        }
    }
}
