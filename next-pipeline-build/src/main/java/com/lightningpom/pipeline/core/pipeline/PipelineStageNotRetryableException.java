package com.lightningpom.pipeline.core.pipeline;

/** A v2 aggregate stage cannot be manually retried in its current state. */
public final class PipelineStageNotRetryableException extends RuntimeException {
    public PipelineStageNotRetryableException(String message) {
        super(message);
    }
}
