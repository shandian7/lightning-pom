package com.lightningpom.pipeline.core.pipeline;

import com.lightningpom.core.pipeline.PipelineDefinitionOptions;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** A versioned, tenant-local set of reusable pipeline stage snapshots. */
public record PipelineTemplate(
        UUID id,
        UUID tenantId,
        String name,
        String description,
        long templateVersion,
        List<PipelineStageSnapshot> stages,
        String createdBy,
        String updatedBy,
        Instant createdAt,
        Instant updatedAt,
        Instant deletedAt,
        PipelineDefinitionOptions options) {

    public PipelineTemplate {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(name, "name");
        description = description == null ? "" : description;
        stages = stages == null ? List.of() : List.copyOf(stages);
        options = options == null ? PipelineDefinitionOptions.v1Defaults() : options;
        Objects.requireNonNull(createdBy, "createdBy");
        Objects.requireNonNull(updatedBy, "updatedBy");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(updatedAt, "updatedAt");
        if (templateVersion < 1) {
            throw new IllegalArgumentException("templateVersion must be at least 1");
        }
    }

    public PipelineTemplate(
            UUID id,
            UUID tenantId,
            String name,
            String description,
            long templateVersion,
            List<PipelineStageSnapshot> stages,
            String createdBy,
            String updatedBy,
            Instant createdAt,
            Instant updatedAt,
            Instant deletedAt) {
        this(
                id,
                tenantId,
                name,
                description,
                templateVersion,
                stages,
                createdBy,
                updatedBy,
                createdAt,
                updatedAt,
                deletedAt,
                PipelineDefinitionOptions.v1Defaults());
    }
}
