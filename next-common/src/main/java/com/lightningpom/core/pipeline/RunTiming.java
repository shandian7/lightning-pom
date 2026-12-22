package com.lightningpom.core.pipeline;

import java.time.Instant;

/** Creation and last-update instants of one run row. */
public record RunTiming(Instant createdAt, Instant updatedAt) {}
