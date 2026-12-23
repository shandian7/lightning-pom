package com.lightningpom.core.pipeline;

import java.util.UUID;

public final class PipelineConflictException extends RuntimeException {
    private final UUID activeRunId;

    public PipelineConflictException(String message, UUID activeRunId) {
        super(message);
        this.activeRunId = activeRunId;
    }

    public UUID activeRunId() {
        return activeRunId;
    }
}
