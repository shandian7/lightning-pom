package com.lightningpom.core.pipeline;

/** The hook's database-backed minimum interval has not elapsed. */
public class PipelineHookRateLimitException extends RuntimeException {
    public PipelineHookRateLimitException(String message) {
        super(message);
    }
}
