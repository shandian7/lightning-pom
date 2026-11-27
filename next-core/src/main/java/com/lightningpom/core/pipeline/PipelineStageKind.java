package com.lightningpom.core.pipeline;

/** The executors supported by the phase-one linear pipeline. */
public enum PipelineStageKind {
    BUILD,
    SCRIPT,
    RELEASE,
    NOTIFY,
    APPROVAL,
    PIPELINE
}
