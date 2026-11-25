package com.lightningpom.core.pipeline;

public final class PipelineCancelNotAllowedException extends RuntimeException {
    public PipelineCancelNotAllowedException(String message) {
        super(message);
    }
}
