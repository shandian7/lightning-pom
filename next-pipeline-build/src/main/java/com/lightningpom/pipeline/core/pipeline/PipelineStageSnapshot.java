package com.lightningpom.pipeline.core.pipeline;

import com.lightningpom.core.pipeline.PipelineDependency;
import com.lightningpom.core.pipeline.PipelineFailurePolicy;
import com.lightningpom.core.pipeline.PipelineStageKind;
import java.util.List;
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
        String parallelGroup,
        List<PipelineDependency> dependsOn,
        PipelineStageOrchestration orchestration)
        implements PipelineStageViewSource {

    public PipelineStageSnapshot {
        Objects.requireNonNull(stageKey, "stageKey");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(config, "config");
        Objects.requireNonNull(failurePolicy, "failurePolicy");
        Objects.requireNonNull(runIf, "runIf");
        dependsOn = dependsOn == null ? List.of() : List.copyOf(dependsOn);
        orchestration = orchestration == null ? PipelineStageOrchestration.empty() : orchestration;
    }

    public PipelineStageSnapshot(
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
        this(
                stageKey,
                kind,
                positionIndex,
                configVersion,
                config,
                failurePolicy,
                runIf,
                timeoutSeconds,
                enabled,
                parallelGroup,
                List.of(),
                PipelineStageOrchestration.empty());
    }
}
