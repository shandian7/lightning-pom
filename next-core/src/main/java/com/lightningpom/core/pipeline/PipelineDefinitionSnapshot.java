package com.lightningpom.core.pipeline;

import java.util.List;
import java.util.Objects;

/** The complete definition frozen into one run; later edits and deletion cannot change it. */
public record PipelineDefinitionSnapshot(
        String name,
        String description,
        boolean enabled,
        int definitionVersion,
        List<PipelineStageSnapshot> stages,
        boolean deliveryFailureAffectsRun,
        PipelineDefinitionOptions options) {

    public PipelineDefinitionSnapshot {
        Objects.requireNonNull(name, "name");
        description = description == null ? "" : description;
        stages = stages == null ? List.of() : List.copyOf(stages);
        options = options == null ? PipelineDefinitionOptions.v1Defaults() : options;
    }

    public PipelineDefinitionSnapshot(
            String name,
            String description,
            boolean enabled,
            int definitionVersion,
            List<PipelineStageSnapshot> stages,
            boolean deliveryFailureAffectsRun) {
        this(
                name,
                description,
                enabled,
                definitionVersion,
                stages,
                deliveryFailureAffectsRun,
                PipelineDefinitionOptions.v1Defaults());
    }

    public PipelineDefinitionSnapshot(
            String name,
            String description,
            boolean enabled,
            int definitionVersion,
            List<PipelineStageSnapshot> stages) {
        this(name, description, enabled, definitionVersion, stages, false);
    }

    public static PipelineDefinitionSnapshot of(PipelineDefinition definition) {
        return of(definition, false);
    }

    public static PipelineDefinitionSnapshot of(PipelineDefinition definition, boolean deliveryFailureAffectsRun) {
        return new PipelineDefinitionSnapshot(
                definition.name(),
                definition.description(),
                definition.enabled(),
                definition.definitionVersion(),
                definition.stages().stream()
                        .filter(PipelineStageDefinition::enabled)
                        .map(stage -> new PipelineStageSnapshot(
                                stage.stageKey(),
                                stage.kind(),
                                stage.positionIndex(),
                                stage.configVersion(),
                                stage.config(),
                                stage.failurePolicy(),
                                stage.runIf(),
                                stage.timeoutSeconds(),
                                stage.enabled(),
                                stage.parallelGroup(),
                                stage.dependsOn(),
                                stage.orchestration()))
                        .toList(),
                deliveryFailureAffectsRun,
                definition.options());
    }
}
