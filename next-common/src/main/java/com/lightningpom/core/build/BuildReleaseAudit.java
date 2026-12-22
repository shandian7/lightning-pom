package com.lightningpom.core.build;

import java.time.Instant;

/** Requester and lifecycle instants of one release target row. */
public record BuildReleaseAudit(String requestedBy, Instant requestedAt, Instant startedAt, Instant finishedAt) {}
