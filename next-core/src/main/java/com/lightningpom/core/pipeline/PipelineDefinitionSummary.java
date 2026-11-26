package com.lightningpom.core.pipeline;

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
        Instant updatedAt) {}
