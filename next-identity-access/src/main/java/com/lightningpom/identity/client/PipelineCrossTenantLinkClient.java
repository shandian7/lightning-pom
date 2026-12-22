package com.lightningpom.identity.client;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * The cross-tenant run links, as the pipeline-build service owns them.
 *
 * <p>A link is the edge between a parent run in one tenant and a child run in another; both ends are named
 * because the authorization is a comparison between them.
 */
public interface PipelineCrossTenantLinkClient {

    /** The links a parent run owns. */
    List<PipelineCrossTenantLinkSummary> linksByParent(UUID parentTenantId, UUID parentRunId);

    /** The link a child run belongs to, if any. */
    Optional<PipelineCrossTenantLinkSummary> findLinkByChild(UUID childTenantId, UUID childRunId);
}
