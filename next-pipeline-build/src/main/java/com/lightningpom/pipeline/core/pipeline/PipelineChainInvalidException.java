package com.lightningpom.pipeline.core.pipeline;

/** A chain edge, expression, revision or parameter mapping is invalid. */
public final class PipelineChainInvalidException extends RuntimeException {
    public PipelineChainInvalidException(String message) {
        super(message);
    }

    public PipelineChainInvalidException(String message, Throwable cause) {
        super(message, cause);
    }
}
