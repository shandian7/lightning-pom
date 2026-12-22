package com.lightningpom.pipeline.controlplane.api.groups;

import com.lightningpom.core.pipeline.PipelineGrant;
import java.util.Set;
import java.util.UUID;

/** Grouped fields for the pipeline grant view. */
public final class PipelineGrantViewGroups {

    private PipelineGrantViewGroups() {}

    public record GrantViewIdentity(
            UUID id,
            UUID tenantId,
            PipelineGrant.Direction direction,
            UUID counterpartyTenantId,
            String counterpartyTenantName) {}

    public record GrantViewDefinitions(
            UUID upstreamDefinitionId,
            String upstreamDefinitionName,
            UUID downstreamDefinitionId,
            String downstreamDefinitionName) {}

    public record GrantViewMeta(
            Set<PipelineGrant.Scope> scopes,
            boolean enabled,
            boolean approved,
            Long expiresAtEpochMillis,
            long createdAtEpochMillis,
            long updatedAtEpochMillis) {}
}
