package com.lightningpom.pipeline.core.pipeline;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface PipelineAdmissionStore {

    void createQueueItem(PipelineQueueItem item);

    Optional<PipelineQueueItem> findQueueItem(UUID tenantId, UUID queueItemId);

    Optional<PipelineQueueItem> findQueueItemGlobally(UUID queueItemId);

    Optional<PipelineQueueItem> findQueueItemForSubject(
            UUID tenantId, PipelineQueueItem.SubjectType subjectType, UUID subjectId);

    List<PipelineQueueItem> queueItems(UUID tenantId, PipelineQueueItem.State state, int limit, long offset);

    int countQueueItems(UUID tenantId, PipelineQueueItem.State state);

    List<PipelineQueueItem> allQueueItems(PipelineQueueItem.State state, int limit, long offset);

    int countAllQueueItems(PipelineQueueItem.State state);

    int countWaitingQueueItems(UUID tenantId);

    boolean claimQueueItem(UUID tenantId, UUID queueItemId, String token, Instant expiresAt, Instant now);

    boolean admitQueueItem(UUID tenantId, UUID queueItemId, String token, Instant now);

    boolean expireQueueItem(UUID tenantId, UUID queueItemId, Instant now);

    boolean cancelQueueItem(UUID tenantId, UUID queueItemId, Instant now);

    boolean admitSubject(UUID tenantId, PipelineQueueItem.SubjectType subjectType, UUID subjectId, Instant now);

    boolean expireSubject(UUID tenantId, PipelineQueueItem.SubjectType subjectType, UUID subjectId, Instant now);

    void lockAdmission(UUID tenantId);

    boolean acquireResourceLock(
            UUID tenantId,
            String lockKey,
            PipelineQueueItem.SubjectType holderType,
            UUID holderId,
            int maxHolders,
            Instant now);

    boolean releaseResourceLock(UUID tenantId, String lockKey, UUID holderId, Instant now);

    int releaseResourceLocksForRun(UUID tenantId, UUID runId, Instant now);

    Optional<PipelineConcurrencyPolicy> findPolicy(UUID tenantId, PipelineConcurrencyPolicy.Scope scope, String key);

    Optional<PipelineConcurrencyPolicy> findPolicyForUpdate(
            UUID tenantId, PipelineConcurrencyPolicy.Scope scope, String key);

    List<PipelineConcurrencyPolicy> policies(int limit, long offset);

    int countPolicies();

    PipelineConcurrencyPolicy savePolicy(PipelineConcurrencyPolicy policy);

    boolean updatePolicy(PipelineConcurrencyPolicy policy, long expectedVersion);
}
