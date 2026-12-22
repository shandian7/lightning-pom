package com.lightningpom.core.pipeline;

/** A chain write or dispatch was attempted while the feature gate is closed. */
public final class PipelineChainsDisabledException extends RuntimeException {
    public PipelineChainsDisabledException(String message) {
        super(message);
    }
}
