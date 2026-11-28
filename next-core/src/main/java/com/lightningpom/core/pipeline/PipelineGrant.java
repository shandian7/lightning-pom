package com.lightningpom.core.pipeline;

import java.time.Instant;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * One half of a cross-tenant pipeline authorization. Both tenants store a mirror row under the same
 * grant id — the downstream tenant's {@code INBOUND} application and the upstream tenant's
 * {@code OUTBOUND} authorization — and a trigger only fires while both mirrors exist, are enabled,
 * were approved, and have not expired.
 */
public record PipelineGrant(
        UUID id,
        UUID tenantId,
        Direction direction,
        UUID counterpartyTenantId,
        UUID upstreamDefinitionId,
        UUID downstreamDefinitionId,
        Set<Scope> scopes,
        boolean enabled,
        Instant expiresAt,
        String createdBy,
        String approvedBy,
        Instant createdAt,
        Instant updatedAt) {

    public enum Direction {
        INBOUND,
        OUTBOUND
    }

    /** What the counterparty may do. Deliberately read/trigger shaped only — nothing here grants a write. */
    public enum Scope {
        TRIGGER,
        CALL,
        READ_STATUS,
        READ_OUTPUT,
        READ_ARTIFACT,
        READ_LOG
    }

    public PipelineGrant {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(direction, "direction");
        Objects.requireNonNull(counterpartyTenantId, "counterpartyTenantId");
        Objects.requireNonNull(upstreamDefinitionId, "upstreamDefinitionId");
        Objects.requireNonNull(downstreamDefinitionId, "downstreamDefinitionId");
        Objects.requireNonNull(createdBy, "createdBy");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(updatedAt, "updatedAt");
        if (tenantId.equals(counterpartyTenantId)) {
            throw new IllegalArgumentException("a pipeline grant cannot stay within one tenant");
        }
        if (scopes == null || scopes.isEmpty()) {
            throw new IllegalArgumentException("a pipeline grant needs at least one scope");
        }
        scopes = Set.copyOf(scopes);
    }

    public boolean expiredAt(Instant now) {
        return expiresAt != null && !now.isBefore(expiresAt);
    }

    /** Both mirrors approved, enabled, unexpired and scoped for triggering — the only dispatch precondition. */
    public boolean triggerableAt(Instant now) {
        return enabled
                && approvedBy != null
                && !expiredAt(now)
                && scopes.contains(Scope.TRIGGER);
    }
}
