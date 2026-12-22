package com.lightningpom.pipeline.core.pipeline;

/** A trigger create or update lost against the row's current state (duplicate kind or stale version). */
public class PipelineTriggerConflictException extends RuntimeException {

    public PipelineTriggerConflictException(String message) {
        super(message);
    }
}
