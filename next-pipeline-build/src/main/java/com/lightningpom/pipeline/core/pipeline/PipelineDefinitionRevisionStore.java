package com.lightningpom.pipeline.core.pipeline;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Tenant-scoped immutable definition revision persistence. */
public interface PipelineDefinitionRevisionStore {

    Optional<PipelineDefinitionRevision> find(UUID tenantId, UUID definitionId, int version);

    default Optional<PipelineDefinitionSnapshot> findSnapshot(UUID tenantId, UUID definitionId, int version) {
        return Optional.empty();
    }

    List<PipelineDefinitionRevision> revisions(
            UUID tenantId, UUID definitionId, Long beforeVersion, int limit, long offset);

    int count(UUID tenantId, UUID definitionId, Long beforeVersion);

    void create(PipelineDefinitionRevision revision);

    int deleteOlderThan(UUID tenantId, UUID definitionId, Instant before);

    int deleteExcess(UUID tenantId, UUID definitionId, int keepLatest);
}
