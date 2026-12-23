package com.lightningpom.pipeline.core.pipeline;

import java.util.UUID;

/** Which trigger this is: its own id, tenant, definition and trigger kind. */
public record TriggerIdentity(UUID id, UUID tenantId, UUID definitionId, PipelineTriggerKind kind) {}
