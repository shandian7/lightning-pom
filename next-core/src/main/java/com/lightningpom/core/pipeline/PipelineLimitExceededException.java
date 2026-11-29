package com.lightningpom.core.pipeline;

/** A declarative pipeline exceeds a documented stage, edge, instance or payload limit. */
public final class PipelineLimitExceededException extends RuntimeException {
    public PipelineLimitExceededException(String message) {
        super(message);
    }
}
