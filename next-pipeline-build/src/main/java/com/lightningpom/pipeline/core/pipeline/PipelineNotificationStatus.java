package com.lightningpom.pipeline.core.pipeline;

/** Actual delivery state; DEAD is not a stage failure. */
public enum PipelineNotificationStatus {
    PENDING,
    SENT,
    DEAD,
    CANCELLED
}
