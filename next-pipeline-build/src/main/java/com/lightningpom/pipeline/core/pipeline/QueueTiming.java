package com.lightningpom.pipeline.core.pipeline;

import java.time.Instant;

/** Queueing, expiry and creation/update instants of one queue item. */
public record QueueTiming(Instant queuedAt, Instant expiresAt, Instant createdAt, Instant updatedAt) {}
