package com.lightningpom.core.pipeline;

public enum PipelineCancelOutcome {
    ACCEPTED,
    CANCELLING,
    ALREADY_TERMINAL,
    RUN_NOT_CANCELLABLE
}
