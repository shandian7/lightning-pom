package com.lightningpom.core.pipeline;

public final class PipelineQueueFullException extends RuntimeException {
    public PipelineQueueFullException(String message) {
        super(message);
    }
}
