package com.lightningpom.core.pipeline;

/** A v2 write or trigger was attempted while its feature gate is closed. */
public final class PipelineDagDisabledException extends RuntimeException {
    public PipelineDagDisabledException(String message) {
        super(message);
    }
}
