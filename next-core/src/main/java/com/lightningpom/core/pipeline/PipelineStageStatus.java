package com.lightningpom.core.pipeline;

public enum PipelineStageStatus {
    QUEUED,
    RUNNING,
    WAITING_APPROVAL,
    SUCCEEDED,
    FAILED,
    SKIPPED,
    CANCELLED,
    PARTIAL,
    ABNORMAL;

    public boolean isTerminal() {
        return this != QUEUED && this != RUNNING && this != WAITING_APPROVAL;
    }
}
