package com.lightningpom.controlplane.session;

import java.util.Objects;

/** A persisted execution result that may let a pipeline advance without waiting for its fallback sweep. */
public record PipelineProgressEvent(String source) {
    public PipelineProgressEvent {
        Objects.requireNonNull(source, "source");
        if (source.isBlank()) {
            throw new IllegalArgumentException("source must not be blank");
        }
    }
}
