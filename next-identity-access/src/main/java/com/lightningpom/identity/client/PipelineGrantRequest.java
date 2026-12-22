package com.lightningpom.identity.client;

import com.lightningpom.core.pipeline.PipelineGrant;
import java.util.Set;
import java.util.UUID;

/**
 * The request that mints one half of a pipeline grant.
 *
 * <p>The shape is the one the pipeline-build service already accepts: the direction this tenant's half
 * points, the counterparty, the two definitions the grant joins, the scopes it carries, whether it starts
 * enabled, and when it expires.
 */
public record PipelineGrantRequest(
        PipelineGrant.Direction direction,
        UUID counterpartyTenantId,
        UUID upstreamDefinitionId,
        UUID downstreamDefinitionId,
        Set<PipelineGrant.Scope> scopes,
        Boolean enabled,
        Long expiresAtEpochMillis) {}
