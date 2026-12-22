package com.lightningpom.pipeline.core.pipeline;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Tenant-scoped persistence for reusable pipeline templates. */
public interface PipelineTemplateStore {

    Optional<PipelineTemplate> find(UUID tenantId, UUID templateId);

    Optional<PipelineTemplate> findByName(UUID tenantId, String name);

    List<PipelineTemplate> templates(UUID tenantId, String name, int limit, long offset);

    int countTemplates(UUID tenantId, String name);

    void create(PipelineTemplate template);

    boolean update(PipelineTemplate template, long expectedVersion);

    boolean softDelete(UUID tenantId, UUID templateId, Instant at);
}
