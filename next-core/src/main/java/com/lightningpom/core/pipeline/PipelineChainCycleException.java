package com.lightningpom.core.pipeline;

/** The tenant's live chain graph contains a cycle. */
public final class PipelineChainCycleException extends RuntimeException {
    public PipelineChainCycleException(String message) {
        super(message);
    }
}
