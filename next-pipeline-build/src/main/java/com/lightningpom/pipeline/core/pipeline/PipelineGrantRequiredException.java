package com.lightningpom.pipeline.core.pipeline;

/** No approved cross-tenant grant covers this trigger. */
public final class PipelineGrantRequiredException extends RuntimeException {
    public PipelineGrantRequiredException(String message) {
        super(message);
    }
}
