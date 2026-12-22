package com.lightningpom.pipeline.core.pipeline;

/** The signed-in operator is not one of the configured approvers. */
public class ApprovalDeniedException extends RuntimeException {
    public ApprovalDeniedException(String message) {
        super(message);
    }
}
