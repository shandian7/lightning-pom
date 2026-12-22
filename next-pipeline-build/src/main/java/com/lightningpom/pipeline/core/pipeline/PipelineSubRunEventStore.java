package com.lightningpom.pipeline.core.pipeline;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Tenant-scoped CAS persistence for asynchronous child-run completion. */
public interface PipelineSubRunEventStore {

    Optional<PipelineSubRunEvent> find(UUID tenantId, UUID parentRunId, UUID parentStageRunId, UUID subRunId);

    List<PipelineSubRunEvent> due(Instant now, int limit);

    boolean create(PipelineSubRunEvent event);

    boolean claim(UUID tenantId, UUID id, String token, Instant expiresAt, Instant now);

    boolean applied(UUID tenantId, UUID id, String token, Instant now);

    boolean failed(UUID tenantId, UUID id, String token, Instant now);
}
