package com.lightningpom.identity.core.usecase;

import com.lightningpom.identity.client.PipelineCrossTenantLinkSummary;
import java.util.UUID;

/**
 * One cross-tenant child link, as a reader of a pipeline run is allowed to see it.
 *
 * <p>A readable link names the child tenant, the child run and the child definition; an unreadable one
 * names none of them and only says that the link exists and where it stands. The state is the link's own,
 * because "the child is still queued" is a fact about the link and not about the reader's permissions.
 */
record ChildLinkAccess(
        UUID parentStageRunId,
        UUID childTenantId,
        UUID childRunId,
        UUID childDefinitionId,
        boolean readable,
        PipelineCrossTenantLinkSummary.LinkState linkState) {}
