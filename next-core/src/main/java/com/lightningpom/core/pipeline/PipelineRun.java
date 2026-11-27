package com.lightningpom.core.pipeline;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** One persisted execution of a pipeline definition. */
public record PipelineRun(
        UUID id,
        UUID tenantId,
        UUID definitionId,
        int definitionVersion,
        String definitionSnapshotJson,
        long runNo,
        PipelineRunStatus status,
        PipelineTriggerSource triggerSource,
        String triggeredBy,
        String idempotencyKey,
        UUID rerunOf,
        Instant cancelRequestedAt,
        Instant cancelDeadlineAt,
        Instant startedAt,
        Instant endedAt,
        String errorCode,
        String errorMessage,
        String leaseOwnerInstanceId,
        Instant leaseExpiresAt,
        Instant heartbeatAt,
        long fencingToken,
        Instant createdAt,
        Instant updatedAt,
        PipelineRunExecution execution) {

    public PipelineRun {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(definitionId, "definitionId");
        Objects.requireNonNull(definitionSnapshotJson, "definitionSnapshotJson");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(triggerSource, "triggerSource");
        Objects.requireNonNull(triggeredBy, "triggeredBy");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(updatedAt, "updatedAt");
        execution = execution == null ? PipelineRunExecution.v1Defaults() : execution;
        if (runNo < 1 || fencingToken < 0) {
            throw new IllegalArgumentException("runNo must be positive and fencingToken non-negative");
        }
        if (status.isTerminal() && endedAt == null) {
            throw new IllegalArgumentException("a terminal pipeline run carries endedAt");
        }
        if (!status.isTerminal() && endedAt != null) {
            throw new IllegalArgumentException("an active pipeline run has no endedAt");
        }
    }

    public PipelineRun(
            UUID id,
            UUID tenantId,
            UUID definitionId,
            int definitionVersion,
            String definitionSnapshotJson,
            long runNo,
            PipelineRunStatus status,
            PipelineTriggerSource triggerSource,
            String triggeredBy,
            String idempotencyKey,
            UUID rerunOf,
            Instant cancelRequestedAt,
            Instant cancelDeadlineAt,
            Instant startedAt,
            Instant endedAt,
            String errorCode,
            String errorMessage,
            String leaseOwnerInstanceId,
            Instant leaseExpiresAt,
            Instant heartbeatAt,
            long fencingToken,
            Instant createdAt,
            Instant updatedAt) {
        this(
                id,
                tenantId,
                definitionId,
                definitionVersion,
                definitionSnapshotJson,
                runNo,
                status,
                triggerSource,
                triggeredBy,
                idempotencyKey,
                rerunOf,
                cancelRequestedAt,
                cancelDeadlineAt,
                startedAt,
                endedAt,
                errorCode,
                errorMessage,
                leaseOwnerInstanceId,
                leaseExpiresAt,
                heartbeatAt,
                fencingToken,
                createdAt,
                updatedAt,
                PipelineRunExecution.v1Defaults());
    }

    public PipelineRun withRunNo(long runNo) {
        return new PipelineRun(
                id,
                tenantId,
                definitionId,
                definitionVersion,
                definitionSnapshotJson,
                runNo,
                status,
                triggerSource,
                triggeredBy,
                idempotencyKey,
                rerunOf,
                cancelRequestedAt,
                cancelDeadlineAt,
                startedAt,
                endedAt,
                errorCode,
                errorMessage,
                leaseOwnerInstanceId,
                leaseExpiresAt,
                heartbeatAt,
                fencingToken,
                createdAt,
                updatedAt,
                execution);
    }

    public boolean isTerminal() {
        return status.isTerminal();
    }

    public Integer activeSlot() {
        if (execution.definitionFormatVersion() == 1) {
            return status == PipelineRunStatus.QUEUED
                            || status == PipelineRunStatus.RUNNING
                            || status == PipelineRunStatus.PAUSED
                    ? 1
                    : null;
        }
        return status == PipelineRunStatus.RUNNING
                        || status == PipelineRunStatus.PAUSED
                        || status == PipelineRunStatus.CANCELLING
                ? 1
                : null;
    }
}
