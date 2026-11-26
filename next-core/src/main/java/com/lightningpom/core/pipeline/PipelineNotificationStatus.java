package com.lightningpom.core.pipeline;

/** Actual delivery state; DEAD is not a stage failure. */
public enum PipelineNotificationStatus {
    PENDING,
    SENT,
    DEAD,
    CANCELLED
}
