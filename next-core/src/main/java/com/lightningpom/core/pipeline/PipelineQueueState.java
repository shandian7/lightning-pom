package com.lightningpom.core.pipeline;

/** Persistent admission state for a v2 run or stage attempt. */
public enum PipelineQueueState {
    WAITING,
    ADMITTED,
    EXPIRED,
    CANCELLED
}
