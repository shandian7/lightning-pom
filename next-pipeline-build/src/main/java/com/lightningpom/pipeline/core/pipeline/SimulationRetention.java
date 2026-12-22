package com.lightningpom.pipeline.core.pipeline;

import java.time.Instant;
import java.util.UUID;

/** Identity, dry-run flag and retention instants of one stored simulation result. */
public record SimulationRetention(
        UUID simulationId, UUID definitionId, boolean dryRun, Instant createdAt, Instant expiresAt) {}
