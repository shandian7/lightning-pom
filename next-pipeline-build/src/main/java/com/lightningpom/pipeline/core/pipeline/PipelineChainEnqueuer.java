package com.lightningpom.pipeline.core.pipeline;

import java.time.Instant;
import java.util.UUID;

/** Writes chain outbox rows in the same transaction as a terminal pipeline run. */
public interface PipelineChainEnqueuer {

    void enqueue(UUID tenantId, UUID runId, Instant now);
}
