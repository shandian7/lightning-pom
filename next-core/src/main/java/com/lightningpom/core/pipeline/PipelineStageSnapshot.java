package com.lightningpom.core.pipeline;

import java.util.Objects;

/** Immutable stage configuration captured when a run is created. */
public record PipelineStageSnapshot(
        String stageKey,
        PipelineStageKind kind,
        int positionIndex,
        int configVersion,
        PipelineStageConfig config,
        PipelineFailurePolicy failurePolicy,
        PipelineRunIf runIf,
        int timeoutSeconds,
        boolean enabled,
        String parallelGroup) {

    public PipelineStageSnapshot {
        Objects.requireNonNull(stageKey, "stageKey");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(config, "config");
        Objects.requireNonNull(failurePolicy, "failurePolicy");
        Objects.requireNonNull(runIf, "runIf");
    }
}
