package com.lightningpom.core.pipeline;

import java.time.Instant;

/** Creation and last-update instants of one chain event. */
public record ChainEventTiming(Instant createdAt, Instant updatedAt) {}
