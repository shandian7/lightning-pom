package com.lightningpom.core.pipeline;

import java.time.Instant;

/** Creation and last-update instants of one cross-tenant run link. */
public record CrossTenantLinkTiming(Instant createdAt, Instant updatedAt) {}
