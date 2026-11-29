package com.lightningpom.core.pipeline;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * The dispatch-time rule for a granted cross-tenant trigger, shared by the chain save path and the
 * reconciler: both mirror rows must exist, match the edge being fired, be approved, enabled and
 * unexpired. Returns the skip reason instead of throwing so the outbox can record it verbatim.
 */
public final class PipelineGrantValidator {

    private PipelineGrantValidator() {}

    public static Optional<String> triggerBlocker(
            PipelineGrant outbound,
            PipelineGrant inbound,
            UUID upstreamTenantId,
            UUID upstreamDefinitionId,
            UUID downstreamDefinitionId,
            Instant now) {
        if (outbound == null
                || inbound == null
                || outbound.direction() != PipelineGrant.Direction.OUTBOUND
                || inbound.direction() != PipelineGrant.Direction.INBOUND) {
            return Optional.of("GRANT_REQUIRED");
        }
        if (!outbound.tenantId().equals(upstreamTenantId)
                || !outbound.counterpartyTenantId().equals(inbound.tenantId())
                || !inbound.counterpartyTenantId().equals(outbound.tenantId())) {
            return Optional.of("GRANT_REQUIRED");
        }
        if (!outbound.upstreamDefinitionId().equals(upstreamDefinitionId)
                || !outbound.downstreamDefinitionId().equals(downstreamDefinitionId)
                || !inbound.upstreamDefinitionId().equals(upstreamDefinitionId)
                || !inbound.downstreamDefinitionId().equals(downstreamDefinitionId)) {
            return Optional.of("GRANT_REQUIRED");
        }
        if (outbound.expiredAt(now) || inbound.expiredAt(now)) {
            return Optional.of("GRANT_EXPIRED");
        }
        if (!outbound.triggerableAt(now) || !inbound.triggerableAt(now)) {
            return Optional.of("GRANT_REQUIRED");
        }
        return Optional.empty();
    }
}
