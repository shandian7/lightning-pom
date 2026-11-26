package com.lightningpom.core.pipeline;

public final class PipelineDisabledException extends RuntimeException {
    public PipelineDisabledException(String message) {
        super(message);
    }
}
