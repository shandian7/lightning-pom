package com.lightningpom.pipeline.core.pipeline;

/** The approval is not pending, has expired, or its run is no longer paused. */
public class ApprovalNotPendingException extends RuntimeException {
    public ApprovalNotPendingException(String message) {
        super(message);
    }
}
