package com.lightningpom.core.pipeline;

import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** One same-tenant edge from an upstream definition to a downstream definition. */
public record PipelineChainTrigger(
        UUID id,
        UUID tenantId,
        UUID upstreamDefinitionId,
        UUID downstreamDefinitionId,
        Integer downstreamDefinitionVersion,
        Map<String, String> parameterMapping,
        OnStatus onStatus,
        String whenExpression,
        OnBusy onBusy,
        int queueTtlSeconds,
        UUID grantId,
        boolean enabled,
        String createdBy,
        Instant createdAt,
        String updatedBy,
        Instant updatedAt,
        Instant deletedAt) {

    public enum OnStatus {
        SUCCEEDED,
        FAILED,
        PARTIAL,
        ABNORMAL,
        CANCELLED,
        ANY;

        public boolean matches(PipelineRunStatus status) {
            return this == ANY || name().equals(status.name());
        }
    }

    public enum OnBusy {
        SKIP,
        QUEUE
    }

    public PipelineChainTrigger {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(upstreamDefinitionId, "upstreamDefinitionId");
        Objects.requireNonNull(downstreamDefinitionId, "downstreamDefinitionId");
        parameterMapping = parameterMapping == null ? Map.of() : Map.copyOf(parameterMapping);
        Objects.requireNonNull(onStatus, "onStatus");
        Objects.requireNonNull(onBusy, "onBusy");
        Objects.requireNonNull(createdBy, "createdBy");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(updatedBy, "updatedBy");
        Objects.requireNonNull(updatedAt, "updatedAt");
        if (upstreamDefinitionId.equals(downstreamDefinitionId)) {
            throw new PipelineChainInvalidException("a pipeline chain cannot target its own definition");
        }
        if (downstreamDefinitionVersion != null && downstreamDefinitionVersion < 1) {
            throw new IllegalArgumentException("downstream definition version must be positive");
        }
        if (parameterMapping.size() > 256) {
            throw new PipelineLimitExceededException("pipeline chain parameter mapping has too many entries");
        }
        if (queueTtlSeconds <= 0 || queueTtlSeconds > 86400) {
            throw new IllegalArgumentException("queueTtlSeconds must be between 1 and 86400");
        }
    }
}
