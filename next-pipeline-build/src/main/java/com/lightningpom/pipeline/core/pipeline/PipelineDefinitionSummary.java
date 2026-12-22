package com.lightningpom.pipeline.core.pipeline;

import com.lightningpom.core.pipeline.PipelineRunStatus;
import java.time.Instant;
import java.util.UUID;

/** The OBSERVER-safe list row: no description, stages, targets, logs or artifacts. */
public record PipelineDefinitionSummary(
        UUID id,
        String name,
        boolean enabled,
        int definitionVersion,
        PipelineRunStatus lastRunStatus,
        UUID activeRunId,
        Instant lastRunAt,
        Instant updatedAt,
        int formatVersion,
        int maxParallelStages) {

    public PipelineDefinitionSummary(
            UUID id,
            String name,
            boolean enabled,
            int definitionVersion,
            PipelineRunStatus lastRunStatus,
            UUID activeRunId,
            Instant lastRunAt,
            Instant updatedAt) {
        this(id, name, enabled, definitionVersion, lastRunStatus, activeRunId, lastRunAt, updatedAt, 1, 8);
    }
}
