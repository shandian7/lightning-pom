package com.lightningpom.core.command;

import java.time.Instant;

/** Creation, start and finish instants of one command run. */
public record CommandRunExecution(Instant createdAt, Instant startedAt, Instant finishedAt) {}
