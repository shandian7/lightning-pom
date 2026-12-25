/*
 * Copyright 2026 LightningPom contributors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.lightningpom.pipeline.core.pipeline;

import com.lightningpom.core.pipeline.PipelineLimitExceededException;
import com.lightningpom.core.pipeline.PipelineRunStatus;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * One same-tenant edge from an upstream definition to a downstream definition.
 *
 * <p>The 17 flat components are grouped into identity, mapping and audit; old accessors delegate.
 */
@SuppressWarnings("PMD.ExcessiveParameterList")
public record PipelineChainTrigger(
        ChainTriggerIdentity identity, ChainTriggerMapping mapping, ChainTriggerAudit audit) {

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
        Objects.requireNonNull(identity, "identity");
        Objects.requireNonNull(mapping, "mapping");
        Objects.requireNonNull(audit, "audit");
        Objects.requireNonNull(identity.id(), "id");
        Objects.requireNonNull(identity.tenantId(), "tenantId");
        Objects.requireNonNull(identity.upstreamDefinitionId(), "upstreamDefinitionId");
        Objects.requireNonNull(identity.downstreamDefinitionId(), "downstreamDefinitionId");
        Objects.requireNonNull(mapping.onStatus(), "onStatus");
        Objects.requireNonNull(mapping.onBusy(), "onBusy");
        Objects.requireNonNull(audit.createdBy(), "createdBy");
        Objects.requireNonNull(audit.createdAt(), "createdAt");
        Objects.requireNonNull(audit.updatedBy(), "updatedBy");
        Objects.requireNonNull(audit.updatedAt(), "updatedAt");
        if (identity.upstreamDefinitionId().equals(identity.downstreamDefinitionId())) {
            throw new PipelineChainInvalidException("a pipeline chain cannot target its own definition");
        }
        if (mapping.downstreamDefinitionVersion() != null && mapping.downstreamDefinitionVersion() < 1) {
            throw new IllegalArgumentException("downstream definition version must be positive");
        }
        Map<String, String> parameterMapping =
                mapping.parameterMapping() == null ? Map.of() : Map.copyOf(mapping.parameterMapping());
        if (parameterMapping.size() > 256) {
            throw new PipelineLimitExceededException("pipeline chain parameter mapping has too many entries");
        }
        if (mapping.queueTtlSeconds() <= 0 || mapping.queueTtlSeconds() > 86400) {
            throw new IllegalArgumentException("queueTtlSeconds must be between 1 and 86400");
        }
        mapping = new ChainTriggerMapping(
                mapping.downstreamDefinitionVersion(),
                parameterMapping,
                mapping.onStatus(),
                mapping.whenExpression(),
                mapping.onBusy(),
                mapping.queueTtlSeconds(),
                mapping.grantId(),
                mapping.enabled());
    }

    public PipelineChainTrigger(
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
        this(
                new ChainTriggerIdentity(id, tenantId, upstreamDefinitionId, downstreamDefinitionId),
                new ChainTriggerMapping(
                        downstreamDefinitionVersion,
                        parameterMapping,
                        onStatus,
                        whenExpression,
                        onBusy,
                        queueTtlSeconds,
                        grantId,
                        enabled),
                new ChainTriggerAudit(createdBy, createdAt, updatedBy, updatedAt, deletedAt));
    }

    public UUID id() {
        return identity.id();
    }

    public UUID tenantId() {
        return identity.tenantId();
    }

    public UUID upstreamDefinitionId() {
        return identity.upstreamDefinitionId();
    }

    public UUID downstreamDefinitionId() {
        return identity.downstreamDefinitionId();
    }

    public Integer downstreamDefinitionVersion() {
        return mapping.downstreamDefinitionVersion();
    }

    public Map<String, String> parameterMapping() {
        return mapping.parameterMapping();
    }

    public OnStatus onStatus() {
        return mapping.onStatus();
    }

    public String whenExpression() {
        return mapping.whenExpression();
    }

    public OnBusy onBusy() {
        return mapping.onBusy();
    }

    public int queueTtlSeconds() {
        return mapping.queueTtlSeconds();
    }

    public UUID grantId() {
        return mapping.grantId();
    }

    public boolean enabled() {
        return mapping.enabled();
    }

    public String createdBy() {
        return audit.createdBy();
    }

    public Instant createdAt() {
        return audit.createdAt();
    }

    public String updatedBy() {
        return audit.updatedBy();
    }

    public Instant updatedAt() {
        return audit.updatedAt();
    }

    public Instant deletedAt() {
        return audit.deletedAt();
    }
}
