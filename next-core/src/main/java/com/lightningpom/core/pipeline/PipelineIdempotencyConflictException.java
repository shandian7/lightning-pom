package com.lightningpom.core.pipeline;

/** An idempotency key was replayed with a different trigger payload. */
public final class PipelineIdempotencyConflictException extends RuntimeException {

    public PipelineIdempotencyConflictException(String message) {
        super(message);
    }
}
