package com.lightningpom.pipeline.core.pipeline;

import com.lightningpom.core.pipeline.PipelineDependency;
import java.util.List;

/** The dependency and orchestration shape of one stage definition. */
public record StageDefinitionGraph(List<PipelineDependency> dependsOn, PipelineStageOrchestration orchestration) {}
