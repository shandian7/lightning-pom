package com.lightningpom.pipeline.core.pipeline;

import java.util.UUID;

/** Which chain trigger this is and which upstream/downstream definitions it connects. */
public record ChainTriggerIdentity(UUID id, UUID tenantId, UUID upstreamDefinitionId, UUID downstreamDefinitionId) {}
