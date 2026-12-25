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

import com.lightningpom.core.asset.SealedSecret;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * A tenant-scoped cron or signed webhook trigger for one pipeline definition.
 *
 * <p>The former 16 flat components are grouped into identity, schedule and claim/timing. The old accessor
 * names delegate to the groups and the 16-arg constructor stays for existing callers.
 */
@SuppressWarnings("PMD.ExcessiveParameterList")
public record PipelineTrigger(TriggerIdentity identity, TriggerSchedule schedule, TriggerClaim claim) {

    public PipelineTrigger {
        Objects.requireNonNull(identity, "identity");
        Objects.requireNonNull(schedule, "schedule");
        Objects.requireNonNull(claim, "claim");
        Objects.requireNonNull(identity.id(), "id");
        Objects.requireNonNull(identity.tenantId(), "tenantId");
        Objects.requireNonNull(identity.definitionId(), "definitionId");
        Objects.requireNonNull(identity.kind(), "kind");
        Objects.requireNonNull(claim.createdAt(), "createdAt");
        Objects.requireNonNull(claim.updatedAt(), "updatedAt");
        if (schedule.minIntervalSeconds() < 0 || schedule.minIntervalSeconds() > 86400) {
            throw new IllegalArgumentException("minIntervalSeconds must be between 0 and 86400");
        }
    }

    public PipelineTrigger(
            UUID id,
            UUID tenantId,
            UUID definitionId,
            PipelineTriggerKind kind,
            String cronExpression,
            String timezone,
            SealedSecret secret,
            boolean enabled,
            Instant nextFireAt,
            Instant lastFiredAt,
            Instant lastMissedAt,
            int minIntervalSeconds,
            String claimToken,
            Instant claimExpiresAt,
            Instant createdAt,
            Instant updatedAt) {
        this(
                new TriggerIdentity(id, tenantId, definitionId, kind),
                new TriggerSchedule(
                        cronExpression,
                        timezone,
                        secret,
                        enabled,
                        nextFireAt,
                        lastFiredAt,
                        lastMissedAt,
                        minIntervalSeconds),
                new TriggerClaim(claimToken, claimExpiresAt, createdAt, updatedAt));
    }

    public UUID id() {
        return identity.id();
    }

    public UUID tenantId() {
        return identity.tenantId();
    }

    public UUID definitionId() {
        return identity.definitionId();
    }

    public PipelineTriggerKind kind() {
        return identity.kind();
    }

    public String cronExpression() {
        return schedule.cronExpression();
    }

    public String timezone() {
        return schedule.timezone();
    }

    public SealedSecret secret() {
        return schedule.secret();
    }

    public boolean enabled() {
        return schedule.enabled();
    }

    public Instant nextFireAt() {
        return schedule.nextFireAt();
    }

    public Instant lastFiredAt() {
        return schedule.lastFiredAt();
    }

    public Instant lastMissedAt() {
        return schedule.lastMissedAt();
    }

    public int minIntervalSeconds() {
        return schedule.minIntervalSeconds();
    }

    public String claimToken() {
        return claim.claimToken();
    }

    public Instant claimExpiresAt() {
        return claim.claimExpiresAt();
    }

    public Instant createdAt() {
        return claim.createdAt();
    }

    public Instant updatedAt() {
        return claim.updatedAt();
    }
}
