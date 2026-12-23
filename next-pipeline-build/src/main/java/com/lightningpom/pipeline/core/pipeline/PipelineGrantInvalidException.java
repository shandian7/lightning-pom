package com.lightningpom.pipeline.core.pipeline;

/** A pipeline grant write or validation failed. */
public final class PipelineGrantInvalidException extends RuntimeException {
    public PipelineGrantInvalidException(String message) {
        super(message);
    }
}
