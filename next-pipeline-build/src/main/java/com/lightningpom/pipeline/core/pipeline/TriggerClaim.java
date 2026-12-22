package com.lightningpom.pipeline.core.pipeline;

import java.time.Instant;

/** The scheduler claim held on one trigger and the row's creation/update instants. */
public record TriggerClaim(String claimToken, Instant claimExpiresAt, Instant createdAt, Instant updatedAt) {}
