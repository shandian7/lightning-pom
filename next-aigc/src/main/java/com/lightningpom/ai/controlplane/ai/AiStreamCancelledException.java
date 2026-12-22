package com.lightningpom.ai.controlplane.ai;

/** The caller stopped the run or its upstream HTTP stream was closed by cancellation. */
public final class AiStreamCancelledException extends RuntimeException {

    public AiStreamCancelledException() {
        super("the AI stream was cancelled", null, false, false);
    }

    public AiStreamCancelledException(Throwable cause) {
        super("the AI stream was cancelled", cause, false, false);
    }
}
