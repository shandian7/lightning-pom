package com.lightningpom.core.pipeline;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** One attempt of one stage in one run, with immutable configuration and resolved-parameter snapshots. */
public record PipelineStageRun(
        UUID id,
        UUID tenantId,
        UUID runId,
        UUID stageDefinitionId,
        String stageKey,
        int attempt,
        String targetKey,
        PipelineTargetKind targetKind,
        UUID targetId,
        PipelineStageStatus status,
        int configVersion,
        String configJson,
        String resolvedConfigJson,
        UUID upstreamStageRunId,
        UUID buildRunId,
        UUID releaseBatchId,
        UUID scriptRunId,
        UUID commandRunId,
        UUID notificationDeliveryId,
        UUID runnerId,
        long logCursor,
        long logBytes,
        long buildLogCursor,
        boolean logTruncated,
        int artifactCount,
        String errorCode,
        String errorMessage,
        String reason,
        Instant timeoutDeadlineAt,
        Instant cancelRequestedAt,
        String cancelAckToken,
        Instant cancelAckAt,
        PipelineCancelResult cancelAckResult,
        Instant startedAt,
        Instant endedAt,
        Instant createdAt,
        Instant updatedAt,
        PipelineStageExecution execution) {

    public PipelineStageRun {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(runId, "runId");
        Objects.requireNonNull(stageKey, "stageKey");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(configJson, "configJson");
        Objects.requireNonNull(resolvedConfigJson, "resolvedConfigJson");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(updatedAt, "updatedAt");
        targetKey = targetKey == null ? "" : targetKey;
        execution = execution == null ? PipelineStageExecution.attemptDefaults() : execution;
        if (execution.rowRole() == PipelineStageRowRole.AGGREGATE && attempt != 0) {
            throw new IllegalArgumentException("an aggregate stage must use attempt 0");
        }
        if (attempt < 1 && execution.rowRole() != PipelineStageRowRole.AGGREGATE) {
            throw new IllegalArgumentException("attempt must be at least 1");
        }
        if (status.isTerminal() && endedAt == null) {
            throw new IllegalArgumentException("a terminal stage carries endedAt");
        }
    }

    public PipelineStageRun(
            UUID id,
            UUID tenantId,
            UUID runId,
            UUID stageDefinitionId,
            String stageKey,
            int attempt,
            String targetKey,
            PipelineTargetKind targetKind,
            UUID targetId,
            PipelineStageStatus status,
            int configVersion,
            String configJson,
            String resolvedConfigJson,
            UUID upstreamStageRunId,
            UUID buildRunId,
            UUID releaseBatchId,
            UUID scriptRunId,
            UUID commandRunId,
            UUID notificationDeliveryId,
            UUID runnerId,
            long logCursor,
            long logBytes,
            long buildLogCursor,
            boolean logTruncated,
            int artifactCount,
            String errorCode,
            String errorMessage,
            String reason,
            Instant timeoutDeadlineAt,
            Instant cancelRequestedAt,
            String cancelAckToken,
            Instant cancelAckAt,
            PipelineCancelResult cancelAckResult,
            Instant startedAt,
            Instant endedAt,
            Instant createdAt,
            Instant updatedAt) {
        this(
                id,
                tenantId,
                runId,
                stageDefinitionId,
                stageKey,
                attempt,
                targetKey,
                targetKind,
                targetId,
                status,
                configVersion,
                configJson,
                resolvedConfigJson,
                upstreamStageRunId,
                buildRunId,
                releaseBatchId,
                scriptRunId,
                commandRunId,
                notificationDeliveryId,
                runnerId,
                logCursor,
                logBytes,
                buildLogCursor,
                logTruncated,
                artifactCount,
                errorCode,
                errorMessage,
                reason,
                timeoutDeadlineAt,
                cancelRequestedAt,
                cancelAckToken,
                cancelAckAt,
                cancelAckResult,
                startedAt,
                endedAt,
                createdAt,
                updatedAt,
                PipelineStageExecution.attemptDefaults());
    }

    public boolean isTerminal() {
        return status.isTerminal();
    }

    public PipelineStageRowRole rowRole() {
        return execution.rowRole();
    }

    public UUID aggregateStageRunId() {
        return execution.aggregateStageRunId();
    }

    public int currentAttempt() {
        return execution.currentAttempt();
    }

    public Instant nextRetryAt() {
        return execution.nextRetryAt();
    }
}
