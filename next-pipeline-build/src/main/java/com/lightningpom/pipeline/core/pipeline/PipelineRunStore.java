package com.lightningpom.pipeline.core.pipeline;

/**
 * The run aggregate as one facet: history and capacity reads plus the admission, lease, cancel and verdict
 * writes. A read-only collaborator still takes {@link PipelineRunQueries} alone.
 */
public interface PipelineRunStore extends PipelineRunQueries, PipelineRunWriter {}
