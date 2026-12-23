package com.lightningpom.pipeline.core.pipeline;

public enum PipelineStageStatus {
    PENDING,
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
        return this != PENDING && this != QUEUED && this != RUNNING && this != WAITING_APPROVAL;
    }
}
