package com.lightningpom.pipeline.core.pipeline;

/** Whether a run performs real work or only records a dry-run outcome. */
public enum PipelineExecutionMode {
    EXECUTE,
    DRY_RUN
}
