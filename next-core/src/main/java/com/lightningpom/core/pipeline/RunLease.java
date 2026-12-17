package com.lightningpom.core.pipeline;

import java.time.Instant;

/** The instance lease and fencing token that own the run's current tick. */
public record RunLease(String leaseOwnerInstanceId, Instant leaseExpiresAt, Instant heartbeatAt, long fencingToken) {}
