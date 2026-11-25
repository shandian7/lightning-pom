package com.lightningpom.core.pipeline;

public enum PipelineRunStatus {
    QUEUED,
    RUNNING,
    PAUSED,
    SUCCEEDED,
    FAILED,
    CANCELLED,
    PARTIAL,
    ABNORMAL;

    public boolean isTerminal() {
        return this != QUEUED && this != RUNNING && this != PAUSED;
    }
}
