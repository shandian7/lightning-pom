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

    /**
     * The save-time rule for a cross-tenant sub-pipeline call: both mirrors must exist, match the exact
     * definition pair, be approved, enabled and unexpired, and carry {@link PipelineGrant.Scope#CALL}.
     */
    public static Optional<String> callBlocker(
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
        if (!callableAt(outbound, now) || !callableAt(inbound, now)) {
            return Optional.of("GRANT_REQUIRED");
        }
        return Optional.empty();
    }

    /** Read authorization for a child run created by the same A OUTBOUND / B INBOUND CALL pair. */
    public static Optional<String> childReadBlocker(
            PipelineGrant outbound,
            PipelineGrant inbound,
            UUID upstreamTenantId,
            UUID upstreamDefinitionId,
            UUID downstreamDefinitionId,
            PipelineGrant.Scope required,
            Instant now) {
        if (outbound == null
                || inbound == null
                || !outbound.id().equals(inbound.id())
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
        return readableAt(outbound, required, now) && readableAt(inbound, required, now)
                ? Optional.empty()
                : Optional.of("GRANT_REQUIRED");
    }

    private static boolean callableAt(PipelineGrant grant, Instant now) {
        return grant.enabled()
                && grant.approvedBy() != null
                && !grant.expiredAt(now)
                && grant.scopes().contains(PipelineGrant.Scope.CALL);
    }

    private static boolean readableAt(PipelineGrant grant, PipelineGrant.Scope required, Instant now) {
        return grant.enabled()
                && grant.approvedBy() != null
                && !grant.expiredAt(now)
                && grant.scopes().contains(required);
    }
}
