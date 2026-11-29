package com.lightningpom.core.pipeline;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** One ordered stage in a reusable definition. */
public record PipelineStageDefinition(
        UUID id,
        UUID tenantId,
        UUID definitionId,
        String stageKey,
        PipelineStageKind kind,
        int positionIndex,
        int configVersion,
        PipelineStageConfig config,
        String configJson,
        PipelineFailurePolicy failurePolicy,
        PipelineRunIf runIf,
        int timeoutSeconds,
        boolean enabled,
        String parallelGroup,
        Instant createdAt,
        Instant updatedAt,
        List<PipelineDependency> dependsOn,
        PipelineStageOrchestration orchestration)
        implements PipelineStageViewSource {

    public PipelineStageDefinition {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(definitionId, "definitionId");
        Objects.requireNonNull(stageKey, "stageKey");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(config, "config");
        Objects.requireNonNull(configJson, "configJson");
        Objects.requireNonNull(failurePolicy, "failurePolicy");
        Objects.requireNonNull(runIf, "runIf");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(updatedAt, "updatedAt");
        dependsOn = dependsOn == null ? List.of() : List.copyOf(dependsOn);
        orchestration = orchestration == null ? PipelineStageOrchestration.empty() : orchestration;
    }

    public PipelineStageDefinition(
            UUID id,
            UUID tenantId,
            UUID definitionId,
            String stageKey,
            PipelineStageKind kind,
            int positionIndex,
            int configVersion,
            PipelineStageConfig config,
            String configJson,
            PipelineFailurePolicy failurePolicy,
            PipelineRunIf runIf,
            int timeoutSeconds,
            boolean enabled,
            String parallelGroup,
            Instant createdAt,
            Instant updatedAt) {
        this(
                id,
                tenantId,
                definitionId,
                stageKey,
                kind,
                positionIndex,
                configVersion,
                config,
                configJson,
                failurePolicy,
                runIf,
                timeoutSeconds,
                enabled,
                parallelGroup,
                createdAt,
                updatedAt,
                List.of(),
                PipelineStageOrchestration.empty());
    }
}
