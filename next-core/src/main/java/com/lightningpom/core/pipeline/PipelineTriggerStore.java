package com.lightningpom.core.pipeline;

import com.lightningpom.core.asset.SealedSecret;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Tenant-scoped persistence and database leases for automatic pipeline triggers. */
public interface PipelineTriggerStore {

    Optional<PipelineTrigger> findHook(UUID hookId);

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
