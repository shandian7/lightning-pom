package com.lightningpom.pipeline.core.pipeline;

import com.lightningpom.core.pipeline.PipelineDefinitionOptions;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** A tenant-scoped reusable pipeline definition. Deletion is soft and names remain reserved. */
public record PipelineDefinition(
        UUID id,
        UUID tenantId,
        String name,
        String description,
        boolean enabled,
        int definitionVersion,
        long nextRunNo,
        String createdBy,
        Instant createdAt,
        String updatedBy,
        Instant updatedAt,
        Instant deletedAt,
        List<PipelineStageDefinition> stages,
        PipelineDefinitionOptions options) {

    public PipelineDefinition {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(createdBy, "createdBy");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(updatedBy, "updatedBy");
        Objects.requireNonNull(updatedAt, "updatedAt");
        description = description == null ? "" : description;
        stages = stages == null ? List.of() : List.copyOf(stages);
        options = options == null ? PipelineDefinitionOptions.v1Defaults() : options;
    }

    public PipelineDefinition(
            UUID id,
            UUID tenantId,
            String name,
            String description,
            boolean enabled,
            int definitionVersion,
            long nextRunNo,
            String createdBy,
            Instant createdAt,
            String updatedBy,
            Instant updatedAt,
            Instant deletedAt,
            List<PipelineStageDefinition> stages) {
        this(
                id,
                tenantId,
                name,
                description,
                enabled,
                definitionVersion,
                nextRunNo,
                createdBy,
                createdAt,
                updatedBy,
                updatedAt,
                deletedAt,
                stages,
                PipelineDefinitionOptions.v1Defaults());
    }
}
