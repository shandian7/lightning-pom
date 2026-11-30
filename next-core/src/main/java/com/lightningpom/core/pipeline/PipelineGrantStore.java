package com.lightningpom.core.pipeline;

import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Tenant-scoped mirror rows of cross-tenant pipeline grants. Each side of an authorization keeps its
 * own row under a shared grant id; dispatch reads both sides, so neither tenant can widen the other's
 * grant by editing its own row.
 */
public interface PipelineGrantStore {

    PipelineGrant create(PipelineGrant grant);

    Optional<PipelineGrant> find(UUID tenantId, UUID grantId);

    /** Locks one mirror when the caller is inside a unit of work. */
    Optional<PipelineGrant> findForUpdate(UUID tenantId, UUID grantId);

    /** The mirror row a counterparty already filed for the same pair and direction. */
    Optional<PipelineGrant> findByScope(
            UUID tenantId,
            PipelineGrant.Direction direction,
            UUID counterpartyTenantId,
            UUID upstreamDefinitionId,
            UUID downstreamDefinitionId);

    /**
     * This tenant's OUTBOUND authorization for a definition pair, found without knowing the counterparty:
     * a sub-pipeline reference names only the callee definition id, and the grant row supplies the tenant.
     */
    Optional<PipelineGrant> findOutbound(UUID tenantId, UUID upstreamDefinitionId, UUID downstreamDefinitionId);

    /**
     * The originating half of a grant, found from the counterparty's side: the approver knows only the
     * grant id and their own tenant, never which tenant filed it.
     */
    Optional<PipelineGrant> findByCounterparty(UUID counterpartyTenantId, UUID grantId);

    List<PipelineGrant> findByUpstream(UUID tenantId, UUID counterpartyTenantId, UUID upstreamDefinitionId);

    PageResult<PipelineGrant> grants(
            UUID tenantId, PipelineGrant.Direction direction, UUID counterpartyTenantId, PageRequest page);

    boolean update(PipelineGrant grant);
}
