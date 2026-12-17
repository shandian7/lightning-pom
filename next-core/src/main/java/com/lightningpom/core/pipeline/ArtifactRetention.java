package com.lightningpom.core.pipeline;

import java.time.Instant;

/** Expiry and creation instants of one artifact index row. */
public record ArtifactRetention(Instant expiresAt, Instant createdAt) {}
