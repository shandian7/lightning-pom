package com.lightningpom.core.pipeline;

public final class ArtifactExpiredException extends RuntimeException {
    public ArtifactExpiredException(String message) {
        super(message);
    }
}
