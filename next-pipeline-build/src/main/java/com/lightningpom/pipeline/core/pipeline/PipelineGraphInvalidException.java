package com.lightningpom.pipeline.core.pipeline;

/** A v2 graph violates a structural, reference or reachability invariant. */
public final class PipelineGraphInvalidException extends RuntimeException {
    public PipelineGraphInvalidException(String message) {
        super(message);
    }
}
