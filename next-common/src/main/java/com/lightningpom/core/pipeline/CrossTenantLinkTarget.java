package com.lightningpom.core.pipeline;

import java.util.UUID;

/** The child-side run/definition a cross-tenant link points at. */
public record CrossTenantLinkTarget(
        UUID childTenantId, UUID childRunId, UUID childDefinitionId, UUID grantId, String instanceKey) {}
