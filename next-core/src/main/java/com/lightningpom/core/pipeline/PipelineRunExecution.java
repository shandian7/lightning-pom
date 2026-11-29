package com.lightningpom.core.pipeline;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** V2 lineage, frozen parameters, admission and execution metadata for one run. */
public record PipelineRunExecution(
        UUID parentRunId,
        UUID rootRunId,
        UUID parentStageRunId,
        int callDepth,
        int chainDepth,
        UUID chainTriggerId,
        String parametersJson,
        String outputsJson,
        String concurrencyKey,
        PipelineQueueState queueState,
        int priority,
        Instant queuedAt,
        Instant queueExpiresAt,
        Instant chainEnqueuedAt,
        Integer definitionRevision,
        int definitionFormatVersion,
        PipelineExecutionMode executionMode) {

    public PipelineRunExecution {
        parametersJson = parametersJson == null ? "{}" : parametersJson;
        outputsJson = outputsJson == null ? "{}" : outputsJson;
        queueState = queueState == null ? PipelineQueueState.WAITING : queueState;
        priority = priority < 0 || priority > 9 ? 5 : priority;
        definitionFormatVersion = definitionFormatVersion == 0 ? 1 : definitionFormatVersion;
        executionMode = executionMode == null ? PipelineExecutionMode.EXECUTE : executionMode;
        if (definitionFormatVersion == 2) {
            Objects.requireNonNull(concurrencyKey, "concurrencyKey");
        }
    }

    public static PipelineRunExecution v1Defaults() {
        return new PipelineRunExecution(
                null,
                null,
                null,
                0,
                0,
                null,
                "{}",
                "{}",
                null,
                PipelineQueueState.WAITING,
                5,
                null,
                null,
                null,
                null,
                1,
                PipelineExecutionMode.EXECUTE);
    }

    public static PipelineRunExecution v2(
            String concurrencyKey,
            String parametersJson,
            PipelineQueueState queueState,
            int priority,
            Instant queuedAt,
            Instant queueExpiresAt) {
        return new PipelineRunExecution(
                null,
                null,
                null,
                0,
                0,
                null,
                parametersJson,
                "{}",
                concurrencyKey,
                queueState,
                priority,
                queuedAt,
                queueExpiresAt,
                null,
                null,
                2,
                PipelineExecutionMode.EXECUTE);
    }

    public PipelineRunExecution withExecutionMode(PipelineExecutionMode executionMode) {
        return new PipelineRunExecution(
                parentRunId,
                rootRunId,
                parentStageRunId,
                callDepth,
                chainDepth,
                chainTriggerId,
                parametersJson,
                outputsJson,
                concurrencyKey,
                queueState,
                priority,
                queuedAt,
                queueExpiresAt,
                chainEnqueuedAt,
                definitionRevision,
                definitionFormatVersion,
                executionMode);
    }

    public PipelineRunExecution withDefinitionRevision(Integer definitionRevision) {
        return new PipelineRunExecution(
                parentRunId,
                rootRunId,
                parentStageRunId,
                callDepth,
                chainDepth,
                chainTriggerId,
                parametersJson,
                outputsJson,
                concurrencyKey,
                queueState,
                priority,
                queuedAt,
                queueExpiresAt,
                chainEnqueuedAt,
                definitionRevision,
                definitionFormatVersion,
                executionMode);
    }

    public PipelineRunExecution withRootRunId(UUID rootRunId) {
        return new PipelineRunExecution(
                parentRunId,
                rootRunId,
                parentStageRunId,
                callDepth,
                chainDepth,
                chainTriggerId,
                parametersJson,
                outputsJson,
                concurrencyKey,
                queueState,
                priority,
                queuedAt,
                queueExpiresAt,
                chainEnqueuedAt,
                definitionRevision,
                definitionFormatVersion,
                executionMode);
    }
}
