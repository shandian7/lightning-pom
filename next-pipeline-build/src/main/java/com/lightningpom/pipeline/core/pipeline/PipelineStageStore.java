package com.lightningpom.pipeline.core.pipeline;

/**
 * The stage aggregate as one facet: row and snapshot reads plus the lifecycle writes and the idempotent retry
 * reset. A read-only collaborator still takes {@link PipelineStageQueries} alone.
 */
public interface PipelineStageStore extends PipelineStageQueries, PipelineStageWriter, PipelineStageRetryStore {}
