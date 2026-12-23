package com.lightningpom.pipeline.core.pipeline;

import java.time.Instant;
import java.util.UUID;

/**
 * Definition writes: create, replace, toggle and soft-delete a pipeline configuration.
 *
 * <p>One facet of {@link PipelineStore}. New code depends on the facet it uses instead of the aggregate
 * facade, so a read-only collaborator cannot accidentally write and a test can fake the three methods it
 * calls rather than all eighty-five.
 */
public interface PipelineDefinitionWriter {

    void createDefinition(PipelineDefinition definition);

    /** Replaces stage rows and increments the definition version; historical stage runs keep their snapshots. */
    boolean updateDefinition(PipelineDefinition definition);

    boolean setDefinitionEnabled(UUID tenantId, UUID definitionId, boolean enabled, Instant at);

    boolean softDeleteDefinition(UUID tenantId, UUID definitionId, Instant at);
}
