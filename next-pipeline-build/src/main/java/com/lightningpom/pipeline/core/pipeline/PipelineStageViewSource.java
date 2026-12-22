package com.lightningpom.pipeline.core.pipeline;

import com.lightningpom.core.pipeline.PipelineDependency;
import com.lightningpom.core.pipeline.PipelineFailurePolicy;
import com.lightningpom.core.pipeline.PipelineStageKind;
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
