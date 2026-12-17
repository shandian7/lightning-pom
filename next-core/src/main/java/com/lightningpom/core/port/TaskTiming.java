package com.lightningpom.core.port;

import java.time.Instant;

/** Creation, due, lease and finish instants of one session task. */
public record TaskTiming(Instant createdAt, Instant dueAt, Instant leaseUntil, Instant finishedAt) {}
