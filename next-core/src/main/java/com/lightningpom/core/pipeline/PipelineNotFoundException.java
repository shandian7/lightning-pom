package com.lightningpom.core.pipeline;

public final class PipelineNotFoundException extends RuntimeException {
    public PipelineNotFoundException(String message) {
        super(message);
    }
}
