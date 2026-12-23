package com.lightningpom.core.build;

import java.time.Instant;

/** Requester and lifecycle instants of one build run. */
public record BuildRunRequest(String requestedBy, Instant requestedAt, Instant startedAt, Instant finishedAt) {}
