package com.lightningpom.infra.jdbc.pipeline;

import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.pipeline.PipelineArtifactIndex;
import com.lightningpom.core.pipeline.PipelineCancelResult;
import com.lightningpom.core.pipeline.PipelineDefinition;
import com.lightningpom.core.pipeline.PipelineNotificationDelivery;
import com.lightningpom.core.pipeline.PipelineQueueState;
import com.lightningpom.core.pipeline.PipelineRun;
import com.lightningpom.core.pipeline.PipelineRunCreation;
import com.lightningpom.core.pipeline.PipelineRunPage;
import com.lightningpom.core.pipeline.PipelineRunStatus;
import com.lightningpom.core.pipeline.PipelineStageLogChunk;
import com.lightningpom.core.pipeline.PipelineStageRetryRequest;
import com.lightningpom.core.pipeline.PipelineStageRun;
import com.lightningpom.core.pipeline.PipelineStageSnapshot;
import com.lightningpom.core.pipeline.PipelineStageStatus;
import com.lightningpom.core.pipeline.PipelineStageUpstreamArtifact;
import com.lightningpom.core.pipeline.PipelineStore;
import com.lightningpom.infra.jdbc.DatabaseVendor;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.ObjectMapper;

/** JDBC persistence for the pipeline aggregate. All multi-row mutations run inside the caller's unit of work. */
public class JdbcPipelineStore implements PipelineStore {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    static final String RUN_COLUMNS =
            "tenant_id, id, definition_id, definition_version, definition_snapshot_json, run_no, status,"
                    + " trigger_source, triggered_by, idempotency_key, rerun_of, cancel_requested_at_epoch_millis,"
                    + " cancel_deadline_at_epoch_millis, started_at_epoch_millis, ended_at_epoch_millis, error_code,"
                    + " error_message, lease_owner_instance_id, lease_expires_at_epoch_millis, heartbeat_at_epoch_millis,"
                    + " fencing_token, created_at_epoch_millis, updated_at_epoch_millis, parent_run_id, root_run_id,"
                    + " parent_stage_run_id, call_depth, chain_depth, chain_trigger_id, parameters_json, outputs_json,"
                    + " concurrency_key, queue_state, priority, queued_at_epoch_millis, queue_expires_at_epoch_millis,"
                    + " chain_enqueued_at_epoch_millis, definition_revision, definition_format_version, execution_mode";

    /** The same list for a query that joins another table and therefore cannot leave the columns unqualified. */

    /** The same 1..100 range the definition validator accepts for maxActiveRuns. */

    // The late acknowledgement: the run is already terminal, so no status changes - only the machine's answer
    // is attached to the stage row and the token has to match the one a stop frame actually carried.

    private final JdbcTemplate jdbc;

    private final DatabaseVendor vendor;
    private final JdbcPipelineDefinitionsStore definitions;
    private final JdbcPipelineArtifactNotificationStore artifacts;
    private final JdbcPipelineStageStore stages;
    private final JdbcPipelineRunStore runs;

    public JdbcPipelineStore(JdbcTemplate jdbc, DatabaseVendor vendor, PlatformTransactionManager transactionManager) {
        this.jdbc = jdbc;
        this.vendor = vendor;
        this.definitions = new JdbcPipelineDefinitionsStore(jdbc);
        this.artifacts = new JdbcPipelineArtifactNotificationStore(jdbc, MAPPER);
        this.stages = new JdbcPipelineStageStore(jdbc, vendor, MAPPER);
        this.runs = new JdbcPipelineRunStore(jdbc, vendor, stages::mirrorAttemptToAggregate);
    }

    @Override
    public Optional<PipelineDefinition> findDefinition(UUID tenantId, UUID definitionId) {
        return definitions.findDefinition(tenantId, definitionId);
    }

    @Override
    public Optional<PipelineDefinition> findDefinitionIncludingDeleted(UUID tenantId, UUID definitionId) {
        return definitions.findDefinitionIncludingDeleted(tenantId, definitionId);
    }

    @Override
    public Optional<PipelineDefinition> findDefinitionByName(UUID tenantId, String name) {
        return definitions.findDefinitionByName(tenantId, name);
    }

    @Override
    public List<PipelineDefinition> definitions(
            UUID tenantId, String name, Boolean enabled, Integer formatVersion, int limit, long offset) {
        return definitions.definitions(tenantId, name, enabled, formatVersion, limit, offset);
    }

    @Override
    public int countDefinitions(UUID tenantId, String name, Boolean enabled, Integer formatVersion) {
        return definitions.countDefinitions(tenantId, name, enabled, formatVersion);
    }

    @Override
    public void createDefinition(PipelineDefinition definition) {
        definitions.createDefinition(definition);
    }

    @Override
    public boolean updateDefinition(PipelineDefinition definition) {
        return definitions.updateDefinition(definition);
    }

    @Override
    public boolean setDefinitionEnabled(UUID tenantId, UUID definitionId, boolean enabled, Instant at) {
        return definitions.setDefinitionEnabled(tenantId, definitionId, enabled, at);
    }

    @Override
    public boolean softDeleteDefinition(UUID tenantId, UUID definitionId, Instant at) {
        return definitions.softDeleteDefinition(tenantId, definitionId, at);
    }

    @Override
    public boolean setRunOutputs(UUID tenantId, UUID runId, String outputsJson, Instant now) {
        return stages.setRunOutputs(tenantId, runId, outputsJson, now);
    }

    @Override
    public void createUpstreamArtifact(PipelineStageUpstreamArtifact link, long runToken) {
        artifacts.createUpstreamArtifact(link, runToken);
    }

    @Override
    public void createMappedArtifact(
            UUID tenantId, UUID runId, UUID stageRunId, UUID upstreamStageRunId, UUID artifactIndexId, Instant at) {
        artifacts.createMappedArtifact(tenantId, runId, stageRunId, upstreamStageRunId, artifactIndexId, at);
    }

    @Override
    public boolean setReleaseBatchIds(UUID tenantId, UUID stageRunId, long runToken, List<UUID> batchIds, Instant at) {
        return artifacts.setReleaseBatchIds(tenantId, stageRunId, runToken, batchIds, at);
    }

    @Override
    public List<UUID> releaseBatchIds(UUID tenantId, UUID stageRunId) {
        return artifacts.releaseBatchIds(tenantId, stageRunId);
    }

    @Override
    public void createArtifact(PipelineArtifactIndex artifact, long runToken) {
        artifacts.createArtifact(artifact, runToken);
    }

    @Override
    public List<PipelineArtifactIndex> artifacts(UUID tenantId, UUID runId) {
        return artifacts.artifacts(tenantId, runId);
    }

    @Override
    public List<PipelineArtifactIndex> artifactsForStage(UUID tenantId, UUID runId, UUID stageRunId, Integer attempt) {
        return artifacts.artifactsForStage(tenantId, runId, stageRunId, attempt);
    }

    @Override
    public Optional<PipelineArtifactIndex> artifact(UUID tenantId, UUID artifactId) {
        return artifacts.artifact(tenantId, artifactId);
    }

    @Override
    public void createNotification(PipelineNotificationDelivery delivery, long runToken) {
        artifacts.createNotification(delivery, runToken);
    }

    @Override
    public boolean claimNotification(
            UUID tenantId, UUID deliveryId, Instant seenNextAttemptAt, Instant leaseUntil, long runToken) {
        return artifacts.claimNotification(tenantId, deliveryId, seenNextAttemptAt, leaseUntil, runToken);
    }

    @Override
    public boolean markNotificationSendStarted(
            UUID tenantId,
            UUID deliveryId,
            Instant expectedNextAttemptAt,
            int expectedAttempts,
            Instant startedAt,
            long runToken) {
        return artifacts.markNotificationSendStarted(
                tenantId, deliveryId, expectedNextAttemptAt, expectedAttempts, startedAt, runToken);
    }

    @Override
    public Optional<PipelineNotificationDelivery> notification(UUID tenantId, UUID deliveryId) {
        return artifacts.notification(tenantId, deliveryId);
    }

    @Override
    public List<PipelineNotificationDelivery> dueNotifications(Instant now, int limit) {
        return artifacts.dueNotifications(now, limit);
    }

    @Override
    public boolean updateNotification(PipelineNotificationDelivery delivery, long runToken) {
        return artifacts.updateNotification(delivery, runToken);
    }

    @Override
    public boolean updateNotification(
            PipelineNotificationDelivery delivery, long runToken, Instant expectedNextAttemptAt, int expectedAttempts) {
        return artifacts.updateNotification(delivery, runToken, expectedNextAttemptAt, expectedAttempts);
    }

    @Override
    public boolean updateNotificationAfterCancel(
            PipelineNotificationDelivery delivery, long runToken, Instant expectedNextAttemptAt, int expectedAttempts) {
        return artifacts.updateNotificationAfterCancel(delivery, runToken, expectedNextAttemptAt, expectedAttempts);
    }

    @Override
    public Optional<PipelineRun> findRun(UUID tenantId, UUID runId) {
        return runs.findRun(tenantId, runId);
    }

    @Override
    public Optional<PipelineRun> findRunByIdempotency(UUID tenantId, UUID definitionId, String idempotencyKey) {
        return runs.findRunByIdempotency(tenantId, definitionId, idempotencyKey);
    }

    @Override
    public Optional<PipelineRun> activeRun(UUID tenantId, UUID definitionId) {
        return runs.activeRun(tenantId, definitionId);
    }

    @Override
    public PipelineRunCreation createRun(PipelineDefinition definition, PipelineRun requested) {
        return runs.createRun(definition, requested);
    }

    @Override
    public PipelineRunPage runHistory(UUID tenantId, UUID definitionId, Long beforeRunNo, int limit) {
        return runs.runHistory(tenantId, definitionId, beforeRunNo, limit);
    }

    @Override
    public PageResult<PipelineRun> runPage(
            UUID tenantId, UUID definitionId, PipelineRunStatus status, Instant from, Instant to, PageRequest page) {
        return runs.runPage(tenantId, definitionId, status, from, to, page);
    }

    @Override
    public Optional<PipelineRun> findRunGlobally(UUID runId) {
        return runs.findRunGlobally(runId);
    }

    @Override
    public List<PipelineRun> queuedRuns(Instant now, int limit) {
        return runs.queuedRuns(now, limit);
    }

    @Override
    public List<PipelineRun> activeRuns(long afterCreatedAtEpochMillis, UUID afterId, int limit) {
        return runs.activeRuns(afterCreatedAtEpochMillis, afterId, limit);
    }

    @Override
    public int countActiveRuns(UUID tenantId) {
        return runs.countActiveRuns(tenantId);
    }

    @Override
    public int countActiveRunsByKey(UUID tenantId, String concurrencyKey) {
        return runs.countActiveRunsByKey(tenantId, concurrencyKey);
    }

    @Override
    public int countActiveRunsByDefinition(UUID tenantId, UUID definitionId) {
        return runs.countActiveRunsByDefinition(tenantId, definitionId);
    }

    @Override
    public int countAllActiveRuns() {
        return runs.countAllActiveRuns();
    }

    @Override
    public int countActiveStages(UUID tenantId) {
        return runs.countActiveStages(tenantId);
    }

    @Override
    public int countActiveStagesByDefinition(UUID tenantId, UUID definitionId) {
        return runs.countActiveStagesByDefinition(tenantId, definitionId);
    }

    @Override
    public int countAllActiveStages() {
        return runs.countAllActiveStages();
    }

    @Override
    public boolean claimRun(
            UUID tenantId, UUID runId, long expectedToken, String owner, Instant leaseExpiresAt, Instant now) {
        return runs.claimRun(tenantId, runId, expectedToken, owner, leaseExpiresAt, now);
    }

    @Override
    public boolean pauseRun(UUID tenantId, UUID runId, long token, Instant now) {
        return runs.pauseRun(tenantId, runId, token, now);
    }

    @Override
    public boolean resumeRun(UUID tenantId, UUID runId, long token, Instant leaseExpiresAt, Instant now) {
        return runs.resumeRun(tenantId, runId, token, leaseExpiresAt, now);
    }

    @Override
    public boolean pauseForApproval(
            UUID tenantId,
            UUID runId,
            UUID stageRunId,
            long token,
            Instant approvalDeadline,
            Instant leaseExpiresAt,
            Instant now) {
        return runs.pauseForApproval(tenantId, runId, stageRunId, token, approvalDeadline, leaseExpiresAt, now);
    }

    @Override
    public boolean heartbeatRun(
            UUID tenantId, UUID runId, long token, String owner, Instant leaseExpiresAt, Instant now) {
        return runs.heartbeatRun(tenantId, runId, token, owner, leaseExpiresAt, now);
    }

    @Override
    public boolean reopenRunForStageRetry(
            UUID tenantId,
            UUID runId,
            PipelineRunStatus expectedStatus,
            String owner,
            Instant leaseExpiresAt,
            Instant now) {
        return runs.reopenRunForStageRetry(tenantId, runId, expectedStatus, owner, leaseExpiresAt, now);
    }

    @Override
    public Optional<PipelineStageRetryRequest> findStageRetryRequest(UUID tenantId, UUID runId, String idempotencyKey) {
        return runs.findStageRetryRequest(tenantId, runId, idempotencyKey);
    }

    @Override
    public boolean createStageRetryRequest(PipelineStageRetryRequest request) {
        return runs.createStageRetryRequest(request);
    }

    @Override
    public boolean recoverRun(
            UUID tenantId, UUID runId, long expectedToken, String owner, Instant leaseExpiresAt, Instant now) {
        return runs.recoverRun(tenantId, runId, expectedToken, owner, leaseExpiresAt, now);
    }

    @Override
    public boolean finishRun(
            UUID tenantId,
            UUID runId,
            long token,
            PipelineRunStatus status,
            String errorCode,
            String errorMessage,
            Instant endedAt) {
        return runs.finishRun(tenantId, runId, token, status, errorCode, errorMessage, endedAt);
    }

    @Override
    public boolean requestRunCancel(UUID tenantId, UUID runId, Instant deadline, Instant requestedAt) {
        return runs.requestRunCancel(tenantId, runId, deadline, requestedAt);
    }

    @Override
    public boolean requestRunTimeout(UUID tenantId, UUID runId, Instant deadline, Instant requestedAt) {
        return runs.requestRunTimeout(tenantId, runId, deadline, requestedAt);
    }

    @Override
    public List<PipelineRun> runsAwaitingCancelAck() {
        return runs.runsAwaitingCancelAck();
    }

    @Override
    public List<PipelineRun> runsAwaitingCancelAckForAgent(UUID tenantId, UUID agentId) {
        return runs.runsAwaitingCancelAckForAgent(tenantId, agentId);
    }

    @Override
    public List<PipelineStageRun> stages(UUID tenantId, UUID runId) {
        return stages.stages(tenantId, runId);
    }

    @Override
    public List<PipelineStageSnapshot> runStageSnapshots(UUID tenantId, UUID runId) {
        return stages.runStageSnapshots(tenantId, runId);
    }

    @Override
    public PipelineStageSnapshot stageSnapshot(UUID tenantId, UUID runId, String stageKey) {
        return stages.stageSnapshot(tenantId, runId, stageKey);
    }

    @Override
    public Optional<PipelineStageRun> findStage(UUID tenantId, UUID stageRunId) {
        return stages.findStage(tenantId, stageRunId);
    }

    @Override
    public Optional<PipelineStageRun> findStageByBuildRun(UUID tenantId, UUID buildRunId) {
        return stages.findStageByBuildRun(tenantId, buildRunId);
    }

    @Override
    public Optional<PipelineStageRun> findStageByCommandId(UUID tenantId, String commandId) {
        return stages.findStageByCommandId(tenantId, commandId);
    }

    @Override
    public void createStage(PipelineStageRun stage, long runToken) {
        stages.createStage(stage, runToken);
    }

    @Override
    public boolean startStage(UUID tenantId, UUID stageRunId, long runToken, Instant startedAt, Instant deadline) {
        return stages.startStage(tenantId, stageRunId, runToken, startedAt, deadline);
    }

    @Override
    public boolean queueStage(
            UUID tenantId,
            UUID stageRunId,
            PipelineQueueState state,
            Instant queuedAt,
            Instant expiresAt,
            String claimToken,
            Instant claimExpiresAt,
            Instant now) {
        return stages.queueStage(tenantId, stageRunId, state, queuedAt, expiresAt, claimToken, claimExpiresAt, now);
    }

    @Override
    public boolean waitStageApproval(
            UUID tenantId, UUID runId, UUID stageRunId, long token, Instant approvalDeadline, Instant now) {
        return stages.waitStageApproval(tenantId, runId, stageRunId, token, approvalDeadline, now);
    }

    @Override
    public boolean requestStageTimeout(UUID tenantId, UUID stageRunId, String ackToken, Instant now) {
        return stages.requestStageTimeout(tenantId, stageRunId, ackToken, now);
    }

    @Override
    public boolean updateStageAggregate(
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
            Instant now) {
        return stages.updateStageAggregate(
                tenantId,
                aggregateStageRunId,
                status,
                errorCode,
                errorMessage,
                reason,
                currentAttempt,
                nextRetryAt,
                lastFailureCode,
                outputsJson,
                endedAt,
                now);
    }

    @Override
    public boolean setStageGraphState(
            UUID tenantId, UUID stageRunId, String conditionResult, String joinResult, Instant now) {
        return stages.setStageGraphState(tenantId, stageRunId, conditionResult, joinResult, now);
    }

    @Override
    public boolean resetStageForRetry(
            UUID tenantId,
            UUID runId,
            UUID stageRunId,
            long runToken,
            PipelineStageStatus status,
            Instant nextRetryAt,
            String outputsJson,
            Instant now) {
        return stages.resetStageForRetry(tenantId, runId, stageRunId, runToken, status, nextRetryAt, outputsJson, now);
    }

    @Override
    public boolean setStageInstancePlan(UUID tenantId, UUID stageRunId, String instancePlanJson, Instant now) {
        return stages.setStageInstancePlan(tenantId, stageRunId, instancePlanJson, now);
    }

    @Override
    public boolean setStageOutputs(UUID tenantId, UUID stageRunId, String outputsJson, Instant now) {
        return stages.setStageOutputs(tenantId, stageRunId, outputsJson, now);
    }

    @Override
    public boolean setStageOutputsIfActive(
            UUID tenantId, UUID runId, UUID stageRunId, long runToken, String outputsJson, Instant now) {
        return stages.setStageOutputsIfActive(tenantId, runId, stageRunId, runToken, outputsJson, now);
    }

    @Override
    public boolean finishStage(
            UUID tenantId,
            UUID runId,
            UUID stageRunId,
            long runToken,
            PipelineStageStatus status,
            String errorCode,
            String errorMessage,
            String reason,
            Instant endedAt) {
        return stages.finishStage(
                tenantId, runId, stageRunId, runToken, status, errorCode, errorMessage, reason, endedAt);
    }

    @Override
    public boolean linkStage(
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
            Instant at) {
        return stages.linkStage(
                tenantId,
                stageRunId,
                runToken,
                buildRunId,
                releaseBatchId,
                scriptRunId,
                commandRunId,
                notificationDeliveryId,
                runnerId,
                upstreamStageRunId,
                at);
    }

    @Override
    public boolean linkStageSubRun(UUID tenantId, UUID stageRunId, long runToken, UUID subRunId, Instant at) {
        return stages.linkStageSubRun(tenantId, stageRunId, runToken, subRunId, at);
    }

    @Override
    public boolean requestStageCancel(UUID tenantId, UUID stageRunId, String ackToken, Instant requestedAt) {
        return stages.requestStageCancel(tenantId, stageRunId, ackToken, requestedAt);
    }

    @Override
    public boolean recordLateCancelAck(
            UUID tenantId,
            UUID runId,
            UUID stageRunId,
            int attempt,
            String ackToken,
            PipelineCancelResult result,
            Instant at) {
        return stages.recordLateCancelAck(tenantId, runId, stageRunId, attempt, ackToken, result, at);
    }

    @Override
    public boolean acknowledgeStageCancel(
            UUID tenantId,
            UUID runId,
            UUID stageRunId,
            int attempt,
            String ackToken,
            PipelineCancelResult result,
            boolean descendantsExited,
            boolean releasePartial,
            Instant at) {
        return stages.acknowledgeStageCancel(
                tenantId, runId, stageRunId, attempt, ackToken, result, descendantsExited, releasePartial, at);
    }

    @Override
    public List<PipelineStageRun> dueStages(Instant now) {
        return stages.dueStages(now);
    }

    @Override
    public void appendLog(
            UUID tenantId,
            UUID runId,
            UUID stageRunId,
            long runToken,
            long seqStart,
            long seqEnd,
            String content,
            long bytes,
            Instant at) {
        stages.appendLog(tenantId, runId, stageRunId, runToken, seqStart, seqEnd, content, bytes, at);
    }

    @Override
    public boolean updateBuildLogCursor(UUID tenantId, UUID stageRunId, long runToken, long cursor, Instant at) {
        return stages.updateBuildLogCursor(tenantId, stageRunId, runToken, cursor, at);
    }

    @Override
    public boolean markLogTruncated(UUID tenantId, UUID stageRunId, long runToken, Instant at) {
        return stages.markLogTruncated(tenantId, stageRunId, runToken, at);
    }

    @Override
    public List<PipelineStageLogChunk> logs(UUID tenantId, UUID stageRunId, Integer attempt, long afterSeq, int limit) {
        return stages.logs(tenantId, stageRunId, attempt, afterSeq, limit);
    }

    @Override
    public int collectLogs(Instant before) {
        return stages.collectLogs(before);
    }
}
