package com.lightningpom.pipeline.core.pipeline;

import java.util.UUID;

/** Which chain outbox event this is: tenant, event id and chain trigger. */
public record ChainEventIdentity(UUID tenantId, UUID id, UUID chainTriggerId) {}
