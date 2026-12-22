package com.lightningpom.core.pipeline;

/** A definition uses an unknown format or attempts an unsupported downgrade. */
public final class PipelineFormatUnsupportedException extends RuntimeException {
    public PipelineFormatUnsupportedException(String message) {
        super(message);
    }
}
