package com.lightningpom.core.pipeline;

import java.util.List;

public interface PipelineStageViewSource {
    String stageKey();

    PipelineStageKind kind();

    int positionIndex();

    int configVersion();

    PipelineStageConfig config();

    default String configJson() {
        return PipelineJson.writeConfig(config());
    }

    PipelineFailurePolicy failurePolicy();

    PipelineRunIf runIf();

    int timeoutSeconds();

    boolean enabled();

    String parallelGroup();

    List<PipelineDependency> dependsOn();

    PipelineStageOrchestration orchestration();
}
