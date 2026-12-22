package com.lightningpom.identity.client;

import java.util.UUID;

/**
 * One cross-tenant run link, as the pipeline-build service reports it.
 *
 * <p>A link is the edge between a parent run in one tenant and a child run in another. Both sides are named
 * because the authorization is a comparison between them: the link's grant, the two tenants, and the two
 * definitions.
 */
public record PipelineCrossTenantLinkSummary(
        UUID parentTenantId,
        UUID parentRunId,
        UUID parentStageRunId,
        UUID parentDefinitionId,
        UUID childTenantId,
        UUID childRunId,
        UUID childDefinitionId,
        UUID grantId,
        LinkState state) {

    /**
     * Where the link is in its delivery: queued, claimed by a worker, applied, or failed.
     *
     * <p>The states are the pipeline-build service's own; they are repeated here because the identity
     * service reads them to decide whether a child run is visible, and a service may not import another
     * service's classes.
     */
    public enum LinkState {
        PENDING,
        CLAIMED,
        APPLIED,
        FAILED
    }
}
