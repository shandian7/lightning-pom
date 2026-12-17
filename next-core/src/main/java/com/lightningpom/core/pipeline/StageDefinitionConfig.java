package com.lightningpom.core.pipeline;

/** The configuration snapshot and execution policy of one stage definition. */
public record StageDefinitionConfig(
        PipelineStageConfig config,
        String configJson,
        PipelineFailurePolicy failurePolicy,
        PipelineRunIf runIf,
        int timeoutSeconds,
        boolean enabled,
        String parallelGroup) {}
