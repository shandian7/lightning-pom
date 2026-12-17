package com.lightningpom.core.pipeline;

import java.util.List;

/** The dependency and orchestration shape of one stage definition. */
public record StageDefinitionGraph(List<PipelineDependency> dependsOn, PipelineStageOrchestration orchestration) {}
