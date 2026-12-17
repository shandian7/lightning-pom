package com.lightningpom.core.pipeline;

import java.util.UUID;

/** The parent-side identity and call depth of one cross-tenant sub-pipeline link. */
public record CrossTenantLinkIdentity(
        UUID id,
        UUID parentTenantId,
        UUID parentRunId,
        UUID parentStageRunId,
        UUID parentDefinitionId,
        int callDepth) {}
