package com.lightningpom.pipeline.core.pipeline;

/** The cross-tenant grant covering this trigger has expired. */
public final class PipelineGrantExpiredException extends RuntimeException {
    public PipelineGrantExpiredException(String message) {
        super(message);
    }
}
