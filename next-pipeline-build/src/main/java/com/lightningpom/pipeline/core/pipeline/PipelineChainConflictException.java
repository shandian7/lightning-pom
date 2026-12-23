package com.lightningpom.pipeline.core.pipeline;

/** Another live chain already owns the same upstream/downstream/status edge. */
public final class PipelineChainConflictException extends RuntimeException {
    public PipelineChainConflictException(String message) {
        super(message);
    }
}
