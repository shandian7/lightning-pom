package com.lightningpom.pipeline.core.pipeline;

public final class ArtifactExpiredException extends RuntimeException {
    public ArtifactExpiredException(String message) {
        super(message);
    }
}
