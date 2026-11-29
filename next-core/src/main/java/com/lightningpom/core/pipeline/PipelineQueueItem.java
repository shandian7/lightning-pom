package com.lightningpom.core.pipeline;

import java.time.Instant;
import java.util.UUID;

public record PipelineQueueItem(
        UUID id,
        UUID tenantId,
        SubjectType subjectType,
        UUID subjectId,
        UUID runId,
        UUID stageRunId,
        String concurrencyKey,
        int priority,
        State state,
        Instant queuedAt,
        Instant expiresAt,
        String claimToken,
        Instant claimExpiresAt,
        Instant createdAt,
        Instant updatedAt) {

    public enum SubjectType {
        RUN,
        STAGE
    }

    public enum State {
        WAITING,
        CLAIMED,
        ADMITTED,
        EXPIRED,
        CANCELLED
    }

    public PipelineQueueItem {
        if (subjectType == null || subjectId == null || runId == null) {
            throw new IllegalArgumentException("queue subject and run are required");
        }
        if (subjectType == SubjectType.RUN && stageRunId != null) {
            throw new IllegalArgumentException("a run queue item cannot name a stage");
        }
        if (subjectType == SubjectType.STAGE && stageRunId == null) {
            throw new IllegalArgumentException("a stage queue item requires a stage run");
        }
        if (concurrencyKey == null || concurrencyKey.isBlank() || concurrencyKey.length() > 128) {
            throw new IllegalArgumentException("queue concurrency key is required");
        }
        if (priority < 0 || priority > 9) {
            throw new IllegalArgumentException("queue priority must be between 0 and 9");
        }
        if (state == null || queuedAt == null || expiresAt == null || createdAt == null || updatedAt == null) {
            throw new IllegalArgumentException("queue lifecycle timestamps are required");
        }
    }
}
