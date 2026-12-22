package com.lightningpom.pipeline.core.pipeline;

/** A condition expression is malformed, unsafe or references unavailable context. */
public final class PipelineConditionInvalidException extends RuntimeException {
    public PipelineConditionInvalidException(String message) {
        super(message);
    }
}
