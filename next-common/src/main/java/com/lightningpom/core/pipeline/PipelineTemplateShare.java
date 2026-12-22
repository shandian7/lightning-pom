package com.lightningpom.core.pipeline;

import java.time.Instant;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * One share record for a tenant-local template. Unlike a cross-tenant grant there is no mirror row: the
 * row lives in the owner's tenant, the recipient is named by {@code granteeTenantId}, and only the
 * recipient's administrators can approve it. Revoking from either side flips {@code enabled} so future
 * instantiations stop while definitions already created keep running.
 */
public record PipelineTemplateShare(
        UUID id,
        UUID tenantId,
        UUID templateId,
        UUID granteeTenantId,
        Set<Scope> scopes,
        boolean enabled,
        Instant expiresAt,
        String createdBy,
        String approvedBy,
        Instant createdAt,
        Instant updatedAt) {

    /** What the recipient may do with the portable view. Nothing here grants a write to the owner. */
    public enum Scope {
        READ,
        INSTANTIATE
    }

    public PipelineTemplateShare {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(templateId, "templateId");
        Objects.requireNonNull(granteeTenantId, "granteeTenantId");
        Objects.requireNonNull(createdBy, "createdBy");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(updatedAt, "updatedAt");
        if (tenantId.equals(granteeTenantId)) {
            throw new IllegalArgumentException("a template share must cross a tenant boundary");
        }
        if (scopes == null || scopes.isEmpty()) {
            throw new IllegalArgumentException("a template share needs at least one scope");
        }
        scopes = Set.copyOf(scopes);
    }

    public boolean expiredAt(Instant now) {
        return expiresAt != null && !now.isBefore(expiresAt);
    }

    public boolean approved() {
        return approvedBy != null;
    }

    /** Approved, enabled, unexpired: the recipient may read the portable view. */
    public boolean visibleAt(Instant now) {
        return enabled && approved() && !expiredAt(now) && !scopes.isEmpty();
    }

    /** Visible and scoped for instantiation. */
    public boolean instantiableAt(Instant now) {
        return visibleAt(now) && scopes.contains(Scope.INSTANTIATE);
    }
}
