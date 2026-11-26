package com.lightningpom.core.pipeline;

/** Durable state of one pipeline approval gate. */
public enum PipelineApprovalStatus {
    PENDING,
    APPROVED,
    REJECTED,
    TIMED_OUT
}
