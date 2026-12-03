package com.lightningpom.core.pipeline;

import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Tenant-scoped persistence for the pipeline aggregate, its logs, artifacts and notification deliveries. */
public interface PipelineStore {

    Optional<PipelineDefinition> findDefinition(UUID tenantId, UUID definitionId);

    Optional<PipelineDefinition> findDefinitionIncludingDeleted(UUID tenantId, UUID definitionId);

    Optional<PipelineDefinition> findDefinitionByName(UUID tenantId, String name);

    List<PipelineDefinition> definitions(
            UUID tenantId, String name, Boolean enabled, Integer formatVersion, int limit, long offset);

    int countDefinitions(UUID tenantId, String name, Boolean enabled, Integer formatVersion);

    void createDefinition(PipelineDefinition definition);

    /** Replaces stage rows and increments the definition version; historical stage runs keep their snapshots. */
    boolean updateDefinition(PipelineDefinition definition);

    boolean setDefinitionEnabled(UUID tenantId, UUID definitionId, boolean enabled, Instant at);

    boolean softDeleteDefinition(UUID tenantId, UUID definitionId, Instant at);

    Optional<PipelineRun> findRun(UUID tenantId, UUID runId);

    Optional<PipelineRun> findRunGlobally(UUID runId);

    Optional<PipelineRun> findRunByIdempotency(UUID tenantId, UUID definitionId, String idempotencyKey);

    Optional<PipelineRun> activeRun(UUID tenantId, UUID definitionId);

    /** Allocates the run number and inserts the run in the caller's transaction. */
    PipelineRunCreation createRun(PipelineDefinition definition, PipelineRun requested);

    PipelineRunPage runHistory(UUID tenantId, UUID definitionId, Long beforeRunNo, int limit);

    /**
     * Tenant-wide run listing with the v2 filters. The {@code from}/{@code to} window is applied to the
     * run's creation time, which every row carries, so a QUEUED run is not silently excluded.
     */
    PageResult<PipelineRun> runPage(
            UUID tenantId, UUID definitionId, PipelineRunStatus status, Instant from, Instant to, PageRequest page);

    List<PipelineRun> activeRuns(long afterCreatedAtEpochMillis, UUID afterId, int limit);

    List<PipelineRun> queuedRuns(Instant now, int limit);

    int countActiveRuns(UUID tenantId);

    int countActiveRunsByKey(UUID tenantId, String concurrencyKey);

    int countActiveRunsByDefinition(UUID tenantId, UUID definitionId);

    int countAllActiveRuns();

    int countActiveStages(UUID tenantId);

    int countActiveStagesByDefinition(UUID tenantId, UUID definitionId);

    int countAllActiveStages();

    boolean claimRun(UUID tenantId, UUID runId, long expectedToken, String owner, Instant leaseExpiresAt, Instant now);

    boolean pauseRun(UUID tenantId, UUID runId, long token, Instant now);

    boolean resumeRun(UUID tenantId, UUID runId, long token, Instant leaseExpiresAt, Instant now);

    boolean pauseForApproval(
            UUID tenantId,
            UUID runId,
            UUID stageRunId,
            long token,
            Instant approvalDeadline,
            Instant leaseExpiresAt,
            Instant now);

    boolean heartbeatRun(UUID tenantId, UUID runId, long token, String owner, Instant leaseExpiresAt, Instant now);

    boolean reopenRunForStageRetry(
            UUID tenantId,
            UUID runId,
            PipelineRunStatus expectedStatus,
            String owner,
            Instant leaseExpiresAt,
            Instant now);

    Optional<PipelineStageRetryRequest> findStageRetryRequest(UUID tenantId, UUID runId, String idempotencyKey);

    boolean createStageRetryRequest(PipelineStageRetryRequest request);

    boolean resetStageForRetry(
            UUID tenantId,
            UUID runId,
            UUID stageRunId,
            long runToken,
            PipelineStageStatus status,
            Instant nextRetryAt,
            String outputsJson,
            Instant now);

    /** Fencing CAS used by the reconciler to take over a stale active run. */
    boolean recoverRun(
            UUID tenantId, UUID runId, long expectedToken, String owner, Instant leaseExpiresAt, Instant now);

    boolean finishRun(
            UUID tenantId,
            UUID runId,
            long token,
            PipelineRunStatus status,
            String errorCode,
            String errorMessage,
            Instant endedAt);

    boolean requestRunCancel(UUID tenantId, UUID runId, Instant deadline, Instant requestedAt);

    boolean requestRunTimeout(UUID tenantId, UUID runId, Instant deadline, Instant requestedAt);

    List<PipelineStageRun> stages(UUID tenantId, UUID runId);

    List<PipelineStageSnapshot> runStageSnapshots(UUID tenantId, UUID runId);

    PipelineStageSnapshot stageSnapshot(UUID tenantId, UUID runId, String stageKey);

    Optional<PipelineStageRun> findStage(UUID tenantId, UUID stageRunId);

    /**
     * The stage run a runner's build belongs to, resolved from the id the machine was handed as
     * {@code BUILD_OPEN.requestId}. A runner reporting its active work knows that id and nothing else, and this
     * is the one lookup that turns the report back into a stage.
     */
    Optional<PipelineStageRun> findStageByBuildRun(UUID tenantId, UUID buildRunId);

    /** The same resolution for a script, whose runner-side identity is {@code COMMAND_DISPATCH_V2.commandId}. */
    Optional<PipelineStageRun> findStageByCommandId(UUID tenantId, String commandId);

    /**
     * Records a cancellation confirmation that arrived after the platform wrote the run off. It writes the
     * acknowledgement fields and never a stage or run status: the terminal verdict stands, the machine's answer
     * is added to it. Returns false when there is no terminal run/stage to attach the answer to.
     */
    boolean recordLateCancelAck(
            UUID tenantId,
            UUID runId,
            UUID stageRunId,
            int attempt,
            String ackToken,
            PipelineCancelResult result,
            Instant at);

    void createStage(PipelineStageRun stage, long runToken);

    boolean startStage(UUID tenantId, UUID stageRunId, long runToken, Instant startedAt, Instant deadline);

    boolean queueStage(
            UUID tenantId,
            UUID stageRunId,
            PipelineQueueState state,
            Instant queuedAt,
            Instant expiresAt,
            String claimToken,
            Instant claimExpiresAt,
            Instant now);

    boolean waitStageApproval(
            UUID tenantId, UUID runId, UUID stageRunId, long token, Instant approvalDeadline, Instant now);

    boolean requestStageTimeout(UUID tenantId, UUID stageRunId, String ackToken, Instant now);

    boolean updateStageAggregate(
            UUID tenantId,
            UUID aggregateStageRunId,
            PipelineStageStatus status,
            String errorCode,
            String errorMessage,
            String reason,
            int currentAttempt,
            Instant nextRetryAt,
            String lastFailureCode,
            String outputsJson,
            Instant endedAt,
            Instant now);

    boolean setStageGraphState(UUID tenantId, UUID stageRunId, String conditionResult, String joinResult, Instant now);

    boolean setStageInstancePlan(UUID tenantId, UUID stageRunId, String instancePlanJson, Instant now);

    boolean setStageOutputs(UUID tenantId, UUID stageRunId, String outputsJson, Instant now);

    boolean setStageOutputsIfActive(
            UUID tenantId, UUID runId, UUID stageRunId, long runToken, String outputsJson, Instant now);

    boolean setRunOutputs(UUID tenantId, UUID runId, String outputsJson, Instant now);

    boolean linkStageSubRun(UUID tenantId, UUID stageRunId, long runToken, UUID subRunId, Instant at);

    boolean finishStage(
            UUID tenantId,
            UUID runId,
            UUID stageRunId,
            long runToken,
            PipelineStageStatus status,
            String errorCode,
            String errorMessage,
            String reason,
            Instant endedAt);

    boolean linkStage(
            UUID tenantId,
            UUID stageRunId,
            long runToken,
            UUID buildRunId,
            UUID releaseBatchId,
            UUID scriptRunId,
            UUID commandRunId,
            UUID notificationDeliveryId,
            UUID runnerId,
            UUID upstreamStageRunId,
            Instant at);

    void createUpstreamArtifact(PipelineStageUpstreamArtifact link, long runToken);

    void createMappedArtifact(
            UUID tenantId, UUID runId, UUID stageRunId, UUID upstreamStageRunId, UUID artifactIndexId, Instant at);

    boolean setReleaseBatchIds(UUID tenantId, UUID stageRunId, long runToken, List<UUID> batchIds, Instant at);

    List<UUID> releaseBatchIds(UUID tenantId, UUID stageRunId);

    boolean requestStageCancel(UUID tenantId, UUID stageRunId, String ackToken, Instant requestedAt);

    boolean acknowledgeStageCancel(
            UUID tenantId,
            UUID runId,
            UUID stageRunId,
            int attempt,
            String ackToken,
            PipelineCancelResult result,
            boolean descendantsExited,
            boolean releasePartial,
            Instant at);

    List<PipelineStageRun> dueStages(Instant now);

    void appendLog(
            UUID tenantId,
            UUID runId,
            UUID stageRunId,
            long runToken,
            long seqStart,
            long seqEnd,
            String content,
            long bytes,
            Instant at);

    boolean updateBuildLogCursor(UUID tenantId, UUID stageRunId, long runToken, long cursor, Instant at);

    boolean markLogTruncated(UUID tenantId, UUID stageRunId, long runToken, Instant at);

    List<PipelineStageLogChunk> logs(UUID tenantId, UUID stageRunId, Integer attempt, long afterSeq, int limit);

    int collectLogs(Instant before);

    void createArtifact(PipelineArtifactIndex artifact, long runToken);

    List<PipelineArtifactIndex> artifacts(UUID tenantId, UUID runId);

    List<PipelineArtifactIndex> artifactsForStage(UUID tenantId, UUID runId, UUID stageRunId, Integer attempt);

    Optional<PipelineArtifactIndex> artifact(UUID tenantId, UUID artifactId);

    void createNotification(PipelineNotificationDelivery delivery, long runToken);

    /**
     * Claims one due delivery for this attempt. Two control-plane instances both read the due list; only the
     * one whose compare-and-set sees the same {@code nextAttemptAt} and current run lease may send, so one
     * notification is not delivered twice and a stale lease cannot start a new attempt.
     */
    boolean claimNotification(
            UUID tenantId, UUID deliveryId, Instant seenNextAttemptAt, Instant leaseUntil, long runToken);

    boolean markNotificationSendStarted(
            UUID tenantId,
            UUID deliveryId,
            Instant expectedNextAttemptAt,
            int expectedAttempts,
            Instant startedAt,
            long runToken);

    Optional<PipelineNotificationDelivery> notification(UUID tenantId, UUID deliveryId);

    List<PipelineNotificationDelivery> dueNotifications(Instant now, int limit);

    boolean updateNotification(PipelineNotificationDelivery delivery, long runToken);

    /** A sender may publish its result only while the claim it won is still current. */
    default boolean updateNotification(
            PipelineNotificationDelivery delivery, long runToken, Instant expectedNextAttemptAt, int expectedAttempts) {
        return updateNotification(delivery, runToken);
    }

    /** Records the real result of a send that was submitted before the run was cancelled. */
    boolean updateNotificationAfterCancel(
            PipelineNotificationDelivery delivery, long runToken, Instant expectedNextAttemptAt, int expectedAttempts);

    List<PipelineRun> runsAwaitingCancelAck();

    List<PipelineRun> runsAwaitingCancelAckForAgent(UUID tenantId, UUID agentId);
}
