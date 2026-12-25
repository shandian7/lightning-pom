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
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Tenant-scoped persistence and database leases for automatic pipeline triggers. */
public interface PipelineTriggerStore {

    Optional<PipelineTrigger> findHook(UUID hookId);

    Optional<PipelineTrigger> find(UUID tenantId, UUID triggerId);

    List<PipelineTrigger> triggers(UUID tenantId, UUID definitionId);

    void upsertCron(
            UUID tenantId,
            UUID definitionId,
            String cronExpression,
            String timezone,
            boolean enabled,
            int minIntervalSeconds,
            Instant nextFireAt,
            Instant now);

    void upsertHook(
            UUID tenantId,
            UUID definitionId,
            boolean enabled,
            int minIntervalSeconds,
            SealedSecret secret,
            Instant now);

    boolean rotateHookSecret(UUID tenantId, UUID triggerId, SealedSecret secret, Instant now);

    /**
     * Rewrites a cron trigger in place. The expected {@code updatedAt} is the row version the caller read:
     * a mismatch means somebody else changed the schedule first and the write must lose rather than clobber.
     */
    boolean updateCron(
            UUID tenantId,
            UUID triggerId,
            String cronExpression,
            String timezone,
            boolean enabled,
            Instant nextFireAt,
            Instant expectedUpdatedAt,
            Instant now);

    /** The hook half of the same compare-and-set; a hook has no schedule to rewrite, only its switch. */
    boolean updateHookEnabled(UUID tenantId, UUID triggerId, boolean enabled, Instant expectedUpdatedAt, Instant now);

    boolean deleteById(UUID tenantId, UUID triggerId);

    boolean delete(UUID tenantId, UUID definitionId, PipelineTriggerKind kind);

    List<PipelineTrigger> dueCron(Instant now, int limit);

    boolean claimCron(
            UUID tenantId, UUID triggerId, Instant expectedFireAt, Instant now, Instant leaseUntil, String claimToken);

    boolean completeCron(
            UUID tenantId,
            UUID triggerId,
            Instant expectedFireAt,
            String claimToken,
            Instant nextFireAt,
            Instant lastFiredAt,
            Instant lastMissedAt,
            Instant now);

    boolean claimHook(UUID tenantId, UUID triggerId, Instant now, int minIntervalSeconds);

    boolean reserveHookRequest(
            UUID tenantId,
            UUID triggerId,
            String idempotencyKey,
            long timestampSeconds,
            String bodySha256,
            Instant now);

    void releaseHookRequest(UUID tenantId, UUID triggerId, String idempotencyKey);

    int cleanupHookRequests(Instant before);
}
