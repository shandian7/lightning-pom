package com.lightningpom.pipeline.core.pipeline;

public final class PipelineQueueFullException extends RuntimeException {
    public PipelineQueueFullException(String message) {
        super(message);
    }
}
