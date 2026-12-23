package com.lightningpom.pipeline.core.pipeline;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * The idempotent stage-retry request and the reset that reopens one stage row.
 *
 * <p>One facet of {@link PipelineStore}. New code depends on the facet it uses instead of the aggregate
 * facade, so a read-only collaborator cannot accidentally write and a test can fake the three methods it
 * calls rather than all eighty-five.
 */
public interface PipelineStageRetryStore {

    Optional<PipelineStageRetryRequest> findStageRetryRequest(UUID tenantId, UUID runId, String idempotencyKey);

    boolean createStageRetryRequest(PipelineStageRetryRequest request);

    boolean resetStageForRetry(
            UUID tenantId,
            UUID runId,
            UUID stageRunId,
            long runToken,
            PipelineStageStatus status,
            Instant nextRetryAt,
            String outputsJson,
            Instant now);
}
