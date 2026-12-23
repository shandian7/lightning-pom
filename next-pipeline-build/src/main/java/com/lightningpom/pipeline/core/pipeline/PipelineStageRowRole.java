package com.lightningpom.pipeline.core.pipeline;

/** Distinguishes a logical v2 stage aggregate from an executable attempt row. */
public enum PipelineStageRowRole {
    AGGREGATE,
    ATTEMPT
}
