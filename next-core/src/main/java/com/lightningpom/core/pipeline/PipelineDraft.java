package com.lightningpom.core.pipeline;

import java.util.List;

/** Validated input shape for creating or replacing a definition. */
public record PipelineDraft(String name, String description, boolean enabled, List<Stage> stages) {

    public record Stage(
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
            String parallelGroup) {}
}
