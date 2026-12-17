package com.lightningpom.core.pipeline;

import java.time.Instant;

/** Creation and last-update instants of one stage definition. */
public record StageDefinitionTiming(Instant createdAt, Instant updatedAt) {}
