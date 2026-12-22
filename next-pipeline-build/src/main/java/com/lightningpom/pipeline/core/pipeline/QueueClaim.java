package com.lightningpom.pipeline.core.pipeline;

import java.time.Instant;

/** The claim held on one queue item. */
public record QueueClaim(String claimToken, Instant claimExpiresAt) {}
