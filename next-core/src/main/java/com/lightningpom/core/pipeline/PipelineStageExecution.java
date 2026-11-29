package com.lightningpom.core.pipeline;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** V2 instance, retry, output and admission metadata for one stage row. */
public record PipelineStageExecution(
        String instanceKey,
        int instanceIndex,
        String matrixValuesJson,
        int maxAttempts,
        int currentAttempt,
        Instant nextRetryAt,
        String lastFailureCode,
        PipelineStageRowRole rowRole,
        UUID aggregateStageRunId,
        UUID parentStageRunId,
        UUID subRunId,
        String conditionResult,
        String joinResult,
        String outputsJson,
        String concurrencyKey,
        PipelineQueueState queueState,
        int priority,
        Instant queuedAt,
        Instant queueExpiresAt,
        String claimToken,
        Instant claimExpiresAt) {

    public PipelineStageExecution {
        instanceKey = instanceKey == null ? "" : instanceKey;
        matrixValuesJson = matrixValuesJson == null ? "{}" : matrixValuesJson;
        maxAttempts = maxAttempts <= 0 ? 1 : maxAttempts;
        currentAttempt = currentAttempt <= 0 ? 1 : currentAttempt;
        rowRole = rowRole == null ? PipelineStageRowRole.ATTEMPT : rowRole;
        outputsJson = outputsJson == null ? "{}" : outputsJson;
        queueState = queueState == null ? PipelineQueueState.WAITING : queueState;
        priority = priority < 0 || priority > 9 ? 5 : priority;
        if (rowRole == PipelineStageRowRole.AGGREGATE) {
            Objects.requireNonNull(instanceKey, "instanceKey");
        }
    }

    public static PipelineStageExecution attemptDefaults() {
        return new PipelineStageExecution(
                "",
                0,
                "{}",
                1,
                1,
                null,
                null,
                PipelineStageRowRole.ATTEMPT,
                null,
                null,
                null,
                null,
                null,
                "{}",
                null,
                PipelineQueueState.WAITING,
                5,
                null,
                null,
                null,
                null);
    }

    public static PipelineStageExecution aggregate(int maxAttempts, String concurrencyKey) {
        return aggregate(maxAttempts, concurrencyKey, "{}");
    }

    public static PipelineStageExecution aggregate(int maxAttempts, String concurrencyKey, String matrixValuesJson) {
        return new PipelineStageExecution(
                "",
                0,
                matrixValuesJson,
                maxAttempts,
                1,
                null,
                null,
                PipelineStageRowRole.AGGREGATE,
                null,
                null,
                null,
                null,
                null,
                "{}",
                concurrencyKey,
                PipelineQueueState.WAITING,
                5,
                null,
                null,
                null,
                null);
    }
}
