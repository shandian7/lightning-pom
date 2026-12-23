package com.lightningpom.pipeline.core.pipeline;

import java.time.Instant;
import java.util.UUID;

/** Delivery state, target downstream run and retry bookkeeping of one chain event. */
public record ChainEventDelivery(
        PipelineChainEvent.State state, String reason, UUID downstreamRunId, int attempts, Instant nextAttemptAt) {}
