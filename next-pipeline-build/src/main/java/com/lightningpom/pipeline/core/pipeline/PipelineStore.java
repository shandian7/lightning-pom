package com.lightningpom.pipeline.core.pipeline;

/**
 * The pipeline aggregate's persistence facade: the compatibility bean that wires every facet together.
 *
 * <p>The interface was split along its consumers (definition reads and writes, run reads and writes, stage
 * reads and writes, retries, artifacts, logs and notifications) so a use case declares the capability it
 * needs. This facade remains the single Spring bean and the implementation type, and exists for the places
 * that genuinely cross every aggregate (the TCK and the composition root). New code should take the narrow
 * facet, not this interface; {@code PipelineStoreFacadeInventoryTest} records the remaining direct users and
 * only lets that list shrink.
 */
public interface PipelineStore
        extends PipelineDefinitionStore,
                PipelineRunStore,
                PipelineStageStore,
                PipelineArtifactStore,
                PipelineLogStore,
                PipelineNotificationStore {}
