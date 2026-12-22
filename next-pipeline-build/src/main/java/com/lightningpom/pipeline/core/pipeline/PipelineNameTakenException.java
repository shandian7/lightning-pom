package com.lightningpom.pipeline.core.pipeline;

public final class PipelineNameTakenException extends RuntimeException {
    public PipelineNameTakenException(String message) {
        super(message);
    }
}
