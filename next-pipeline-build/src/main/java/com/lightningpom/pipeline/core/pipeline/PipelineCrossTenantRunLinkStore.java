package com.lightningpom.pipeline.core.pipeline;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Persistence for cross-tenant lineage and asynchronous child-result delivery. */
public interface PipelineCrossTenantRunLinkStore {

    PipelineCrossTenantRunLink link(PipelineCrossTenantRunLink link);

    Optional<PipelineCrossTenantRunLink> find(UUID parentTenantId, UUID parentRunId, UUID parentStageRunId);

    Optional<PipelineCrossTenantRunLink> findByChild(UUID childTenantId, UUID childRunId);

    List<PipelineCrossTenantRunLink> linksByParent(UUID parentTenantId, UUID parentRunId);

    List<PipelineCrossTenantRunLink> due(Instant now, int limit);

    boolean claim(
            UUID parentTenantId, UUID parentRunId, UUID parentStageRunId, String token, Instant expiresAt, Instant now);

    boolean retry(
            UUID parentTenantId,
            UUID parentRunId,
            UUID parentStageRunId,
            String token,
            String lastError,
            Instant nextAttemptAt,
            Instant now);

    boolean applied(UUID parentTenantId, UUID parentRunId, UUID parentStageRunId, String token, Instant now);

    boolean failed(
            UUID parentTenantId, UUID parentRunId, UUID parentStageRunId, String token, String lastError, Instant now);

    boolean markApplied(UUID parentTenantId, UUID parentRunId, UUID parentStageRunId, Instant now);
}
