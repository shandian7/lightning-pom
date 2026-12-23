package com.lightningpom.pipeline.controlplane.controller;

import com.lightningpom.core.pipeline.PipelineGrant;
import java.util.Set;

public record SaveGrant(
        PipelineGrant.Direction direction,
        String counterpartyTenantId,
        String upstreamDefinitionId,
        String downstreamDefinitionId,
        Set<PipelineGrant.Scope> scopes,
        Boolean enabled,
        Long expiresAtEpochMillis) {}
