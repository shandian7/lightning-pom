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

import com.lightningpom.core.pipeline.PipelineRunStatus;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Durable outbox event for one upstream run and one chain edge.
 *
 * <p>The 17 flat components are grouped into identity, edge, delivery, claim and timing; old accessors delegate.
 */
@SuppressWarnings("PMD.ExcessiveParameterList")
public record PipelineChainEvent(
        ChainEventIdentity identity,
        ChainEventEdge edge,
        ChainEventDelivery delivery,
        ChainEventClaim claim,
        ChainEventTiming timing) {

    public enum State {
        PENDING,
        CLAIMED,
        STARTED,
        SKIPPED,
        FAILED,
        EXPIRED
    }

    public PipelineChainEvent {
        Objects.requireNonNull(identity, "identity");
        Objects.requireNonNull(edge, "edge");
        Objects.requireNonNull(delivery, "delivery");
        Objects.requireNonNull(claim, "claim");
        Objects.requireNonNull(timing, "timing");
        Objects.requireNonNull(identity.tenantId(), "tenantId");
        Objects.requireNonNull(identity.id(), "id");
        Objects.requireNonNull(identity.chainTriggerId(), "chainTriggerId");
        Objects.requireNonNull(edge.upstreamDefinitionId(), "upstreamDefinitionId");
        Objects.requireNonNull(edge.downstreamDefinitionId(), "downstreamDefinitionId");
        Objects.requireNonNull(edge.upstreamRunId(), "upstreamRunId");
        Objects.requireNonNull(edge.upstreamStatus(), "upstreamStatus");
        Objects.requireNonNull(edge.onStatus(), "onStatus");
        Objects.requireNonNull(delivery.state(), "state");
        Objects.requireNonNull(timing.createdAt(), "createdAt");
        Objects.requireNonNull(timing.updatedAt(), "updatedAt");
        if (delivery.attempts() < 0) {
            throw new IllegalArgumentException("attempts must be non-negative");
        }
        if (delivery.reason() != null && delivery.reason().length() > 64) {
            throw new IllegalArgumentException("chain event reason exceeds 64 characters");
        }
    }

    public PipelineChainEvent(
            UUID tenantId,
            UUID id,
            UUID chainTriggerId,
            UUID upstreamDefinitionId,
            UUID downstreamDefinitionId,
            UUID upstreamRunId,
            PipelineRunStatus upstreamStatus,
            PipelineChainTrigger.OnStatus onStatus,
            State state,
            String reason,
            UUID downstreamRunId,
            int attempts,
            Instant nextAttemptAt,
            String claimToken,
            Instant claimExpiresAt,
            Instant createdAt,
            Instant updatedAt) {
        this(
                new ChainEventIdentity(tenantId, id, chainTriggerId),
                new ChainEventEdge(
                        upstreamDefinitionId, downstreamDefinitionId, upstreamRunId, upstreamStatus, onStatus),
                new ChainEventDelivery(state, reason, downstreamRunId, attempts, nextAttemptAt),
                new ChainEventClaim(claimToken, claimExpiresAt),
                new ChainEventTiming(createdAt, updatedAt));
    }

    public UUID tenantId() {
        return identity.tenantId();
    }

    public UUID id() {
        return identity.id();
    }

    public UUID chainTriggerId() {
        return identity.chainTriggerId();
    }

    public UUID upstreamDefinitionId() {
        return edge.upstreamDefinitionId();
    }

    public UUID downstreamDefinitionId() {
        return edge.downstreamDefinitionId();
    }

    public UUID upstreamRunId() {
        return edge.upstreamRunId();
    }

    public PipelineRunStatus upstreamStatus() {
        return edge.upstreamStatus();
    }

    public PipelineChainTrigger.OnStatus onStatus() {
        return edge.onStatus();
    }

    public State state() {
        return delivery.state();
    }

    public String reason() {
        return delivery.reason();
    }

    public UUID downstreamRunId() {
        return delivery.downstreamRunId();
    }

    public int attempts() {
        return delivery.attempts();
    }

    public Instant nextAttemptAt() {
        return delivery.nextAttemptAt();
    }

    public String claimToken() {
        return claim.claimToken();
    }

    public Instant claimExpiresAt() {
        return claim.claimExpiresAt();
    }

    public Instant createdAt() {
        return timing.createdAt();
    }

    public Instant updatedAt() {
        return timing.updatedAt();
    }
}
