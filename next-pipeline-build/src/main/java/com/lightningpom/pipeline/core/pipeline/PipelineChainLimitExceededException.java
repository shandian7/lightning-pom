package com.lightningpom.pipeline.core.pipeline;

/** A chain graph exceeds its documented fan-out, fan-in or mapping bound. */
public final class PipelineChainLimitExceededException extends RuntimeException {
    public PipelineChainLimitExceededException(String message) {
        super(message);
    }
}
