package com.lightningpom.pipeline.core.pipeline;

/** A correctly signed webhook delivery was already consumed. */
public class PipelineHookReplayException extends RuntimeException {
    public PipelineHookReplayException(String message) {
        super(message);
    }
}
