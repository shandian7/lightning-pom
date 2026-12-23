package com.lightningpom.pipeline.core.pipeline;

import com.lightningpom.core.pipeline.PipelineFailurePolicy;

/** The configuration snapshot and execution policy of one stage definition. */
public record StageDefinitionConfig(
        PipelineStageConfig config,
        String configJson,
        PipelineFailurePolicy failurePolicy,
        PipelineRunIf runIf,
        int timeoutSeconds,
        boolean enabled,
        String parallelGroup) {}
