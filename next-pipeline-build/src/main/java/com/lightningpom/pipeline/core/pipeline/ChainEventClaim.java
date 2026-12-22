package com.lightningpom.pipeline.core.pipeline;

import java.time.Instant;

/** The dispatcher claim held on one chain event. */
public record ChainEventClaim(String claimToken, Instant claimExpiresAt) {}
