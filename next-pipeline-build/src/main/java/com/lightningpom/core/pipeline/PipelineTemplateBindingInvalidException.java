package com.lightningpom.core.pipeline;

/** A cross-tenant template view could not be bound to resources of the receiving tenant. */
public final class PipelineTemplateBindingInvalidException extends RuntimeException {

    public PipelineTemplateBindingInvalidException(String message) {
        super(message);
    }
}
