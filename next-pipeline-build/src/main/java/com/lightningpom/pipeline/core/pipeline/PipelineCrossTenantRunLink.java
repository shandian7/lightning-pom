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

import com.lightningpom.core.pipeline.CrossTenantLinkIdentity;
import com.lightningpom.core.pipeline.CrossTenantLinkTarget;
import com.lightningpom.core.pipeline.CrossTenantLinkTiming;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Authoritative parent/child relationship for one cross-tenant sub-pipeline invocation.
 *
 * <p>The 21 flat components are grouped into identity, target, delivery and timing; old accessors delegate.
 */
@SuppressWarnings("PMD.ExcessiveParameterList")
public record PipelineCrossTenantRunLink(
        CrossTenantLinkIdentity identity,
        CrossTenantLinkTarget target,
        CrossTenantLinkDelivery delivery,
        CrossTenantLinkTiming timing) {

    public PipelineCrossTenantRunLink {
        Objects.requireNonNull(identity, "identity");
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(delivery, "delivery");
        Objects.requireNonNull(timing, "timing");
        Objects.requireNonNull(identity.id(), "id");
        Objects.requireNonNull(identity.parentTenantId(), "parentTenantId");
        Objects.requireNonNull(identity.parentRunId(), "parentRunId");
        Objects.requireNonNull(identity.parentStageRunId(), "parentStageRunId");
        Objects.requireNonNull(identity.parentDefinitionId(), "parentDefinitionId");
        Objects.requireNonNull(target.childTenantId(), "childTenantId");
        Objects.requireNonNull(target.childRunId(), "childRunId");
        Objects.requireNonNull(target.childDefinitionId(), "childDefinitionId");
        Objects.requireNonNull(target.grantId(), "grantId");
        Objects.requireNonNull(delivery.mode(), "mode");
        Objects.requireNonNull(delivery.state(), "state");
        Objects.requireNonNull(delivery.nextAttemptAt(), "nextAttemptAt");
        Objects.requireNonNull(timing.createdAt(), "createdAt");
        Objects.requireNonNull(timing.updatedAt(), "updatedAt");
        if (identity.parentTenantId().equals(target.childTenantId())) {
            throw new IllegalArgumentException("a cross-tenant run link must span two tenants");
        }
        if (identity.callDepth() < 0 || identity.callDepth() > 8) {
            throw new IllegalArgumentException("sub-pipeline call depth must be between 0 and 8");
        }
        if (delivery.attempts() < 0) {
            throw new IllegalArgumentException("run link attempts cannot be negative");
        }
        target = new CrossTenantLinkTarget(
                target.childTenantId(),
                target.childRunId(),
                target.childDefinitionId(),
                target.grantId(),
                target.instanceKey() == null ? "" : target.instanceKey());
    }

    public PipelineCrossTenantRunLink(
            UUID id,
            UUID parentTenantId,
            UUID parentRunId,
            UUID parentStageRunId,
            UUID parentDefinitionId,
            UUID childTenantId,
            UUID childRunId,
            UUID childDefinitionId,
            UUID grantId,
            String instanceKey,
            int callDepth,
            Mode mode,
            State state,
            int attempts,
            Instant nextAttemptAt,
            String claimToken,
            Instant claimExpiresAt,
            String lastError,
            Instant appliedAt,
            Instant createdAt,
            Instant updatedAt) {
        this(
                new CrossTenantLinkIdentity(
                        id, parentTenantId, parentRunId, parentStageRunId, parentDefinitionId, callDepth),
                new CrossTenantLinkTarget(childTenantId, childRunId, childDefinitionId, grantId, instanceKey),
                new CrossTenantLinkDelivery(
                        mode, state, attempts, nextAttemptAt, claimToken, claimExpiresAt, lastError, appliedAt),
                new CrossTenantLinkTiming(createdAt, updatedAt));
    }

    public UUID id() {
        return identity.id();
    }

    public UUID parentTenantId() {
        return identity.parentTenantId();
    }

    public UUID parentRunId() {
        return identity.parentRunId();
    }

    public UUID parentStageRunId() {
        return identity.parentStageRunId();
    }

    public UUID parentDefinitionId() {
        return identity.parentDefinitionId();
    }

    public int callDepth() {
        return identity.callDepth();
    }

    public UUID childTenantId() {
        return target.childTenantId();
    }

    public UUID childRunId() {
        return target.childRunId();
    }

    public UUID childDefinitionId() {
        return target.childDefinitionId();
    }

    public UUID grantId() {
        return target.grantId();
    }

    public String instanceKey() {
        return target.instanceKey();
    }

    public Mode mode() {
        return delivery.mode();
    }

    public State state() {
        return delivery.state();
    }

    public int attempts() {
        return delivery.attempts();
    }

    public Instant nextAttemptAt() {
        return delivery.nextAttemptAt();
    }

    public String claimToken() {
        return delivery.claimToken();
    }

    public Instant claimExpiresAt() {
        return delivery.claimExpiresAt();
    }

    public String lastError() {
        return delivery.lastError();
    }

    public Instant appliedAt() {
        return delivery.appliedAt();
    }

    public Instant createdAt() {
        return timing.createdAt();
    }

    public Instant updatedAt() {
        return timing.updatedAt();
    }

    public enum Mode {
        SYNC,
        ASYNC
    }

    public enum State {
        PENDING,
        CLAIMED,
        APPLIED,
        FAILED
    }
}
