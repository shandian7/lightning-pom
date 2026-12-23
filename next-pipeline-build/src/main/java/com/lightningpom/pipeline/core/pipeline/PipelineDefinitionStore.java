package com.lightningpom.pipeline.core.pipeline;

/**
 * The definition aggregate as one facet: the read side a list or lookup needs, plus the writes that create,
 * replace, toggle and delete. A read-only collaborator still takes {@link PipelineDefinitionQueries} alone.
 */
public interface PipelineDefinitionStore extends PipelineDefinitionQueries, PipelineDefinitionWriter {}
