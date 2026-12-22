package com.lightningpom.pipeline.core.pipeline;

public enum PipelineCancelResult {
    PENDING,
    EXITED,
    ALREADY_EXITED,
    NOT_FOUND,
    UNREACHABLE,
    TIMEOUT
}
