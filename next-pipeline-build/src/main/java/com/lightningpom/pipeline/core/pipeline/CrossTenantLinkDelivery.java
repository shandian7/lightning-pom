package com.lightningpom.pipeline.core.pipeline;

import java.time.Instant;

/** Delivery state, claim and retry bookkeeping of one cross-tenant run link. */
public record CrossTenantLinkDelivery(
        PipelineCrossTenantRunLink.Mode mode,
        PipelineCrossTenantRunLink.State state,
        int attempts,
        Instant nextAttemptAt,
        String claimToken,
        Instant claimExpiresAt,
        String lastError,
        Instant appliedAt) {}
