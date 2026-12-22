package com.lightningpom.pipeline.core.pipeline;

public final class PipelineCancelNotAllowedException extends RuntimeException {
    public PipelineCancelNotAllowedException(String message) {
        super(message);
    }
}
