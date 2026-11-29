package com.lightningpom.core.pipeline;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Storage for template shares. Rows always live in the template owner's tenant; the recipient side is
 * keyed on {@code grantee_tenant_id}, which is why an approval and an inbound listing are deliberately
 * cross-tenant statements rather than tenant-scoped ones.
 */
public interface PipelineTemplateShareStore {

    enum Direction {
        /** Shares this tenant filed as the template owner. */
        OUTBOUND,
        /** Shares another tenant addressed to this one. */
        INBOUND
    }

    enum State {
        /** Filed, waiting for the recipient's administrator. */
        PENDING,
        /** Approved and still usable. */
        APPROVED,
        /** Withdrawn by either side. */
        REVOKED,
        /** Past its expiry without a revoke. */
        EXPIRED
    }

    PipelineTemplateShare create(PipelineTemplateShare share);

    /** A share visible from either side: the owner's tenant column or the recipient's grantee column. */
    Optional<PipelineTemplateShare> findAcrossSides(UUID tenantId, UUID shareId);

    /** The recipient's view of one share; only rows addressed to {@code granteeTenantId} are returned. */
    Optional<PipelineTemplateShare> findReceived(UUID granteeTenantId, UUID shareId);

    Optional<PipelineTemplateShare> findByPair(UUID tenantId, UUID templateId, UUID granteeTenantId);

    /** The newest approved, enabled and unexpired share addressed to {@code granteeTenantId}. */
    Optional<PipelineTemplateShare> findVisibleForGrantee(UUID granteeTenantId, UUID templateId, Instant now);

    /**
     * One side's share rows, newest first. Share metadata is bounded by construction (fifty per
     * template), so the use case filters the state and cuts the page; this is not a run table.
     */
    List<PipelineTemplateShare> shares(UUID tenantId, Direction direction);

    /** How many share rows (any state except revoked) the template already has; the cap is 50. */
    int countForTemplate(UUID tenantId, UUID templateId);

    /** CAS: only an unapproved, enabled row is approved. Returns false when another caller won. */
    boolean approve(UUID granteeTenantId, UUID shareId, String approver, Instant now);

    /** CAS: either side may revoke an enabled row. Returns false when it was already revoked. */
    boolean revoke(UUID tenantId, UUID shareId, Instant now);
}
