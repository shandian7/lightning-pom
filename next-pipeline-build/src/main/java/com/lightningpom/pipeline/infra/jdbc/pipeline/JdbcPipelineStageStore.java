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
package com.lightningpom.pipeline.infra.jdbc.pipeline;

import com.lightningpom.core.pipeline.PipelineConflictException;
import com.lightningpom.pipeline.core.pipeline.PipelineCancelResult;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineLogEncoding;
import com.lightningpom.pipeline.core.pipeline.PipelineQueueState;
import com.lightningpom.pipeline.core.pipeline.PipelineStageLogChunk;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRowRole;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineStageStatus;
import com.lightningpom.pipeline.core.pipeline.PipelineState;
import com.lightningpom.platform.infra.jdbc.DatabaseVendor;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/**
 * The stage half of the pipeline store: the persisted state machine, its aggregates and outputs, sub-run links,
 * cancel bookkeeping, and the append-only log with its read cursors.
 *
 * <p>Split out of {@link JdbcPipelineStore}; every statement is verbatim from there.
 */
final class JdbcPipelineStageStore {

    private final JdbcTemplate jdbc;
    private final DatabaseVendor vendor;
    private final ObjectMapper mapper;

    JdbcPipelineStageStore(JdbcTemplate jdbc, DatabaseVendor vendor, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.vendor = vendor;
        this.mapper = mapper;
    }

    private static final String STAGE_RUN_COLUMNS =
            "tenant_id, id, run_id, stage_definition_id, stage_key, attempt, target_key, target_kind, target_id,"
                    + " status, config_version, config_json, resolved_config_json, upstream_stage_run_id, build_run_id,"
                    + " release_batch_id, script_run_id, command_run_id, notification_delivery_id, runner_id, log_cursor,"
                    + " log_bytes, build_log_cursor, log_truncated, artifact_count, error_code, error_message, reason,"
                    + " timeout_deadline_at_epoch_millis, cancel_requested_at_epoch_millis, cancel_ack_token,"
                    + " cancel_ack_at_epoch_millis, cancel_ack_result, started_at_epoch_millis, ended_at_epoch_millis,"
                    + " created_at_epoch_millis, updated_at_epoch_millis, release_batch_ids_json, instance_key,"
                    + " instance_index, matrix_values_json, max_attempts, current_attempt, next_retry_at_epoch_millis,"
                    + " last_failure_code, row_role, aggregate_stage_run_id, parent_stage_run_id, sub_run_id,"
                    + " condition_result, join_result, outputs_json, concurrency_key, queue_state, priority,"
                    + " queued_at_epoch_millis, queue_expires_at_epoch_millis, claim_token, claim_expires_at_epoch_millis";
    private static final String STAGE_RUN_COLUMNS_QUALIFIED = "s." + STAGE_RUN_COLUMNS.replace(", ", ", s.");
    private static final String START_STAGE =
            "UPDATE pipeline_stage_run SET status = 'RUNNING', started_at_epoch_millis = ?,"
                    + " queue_state = 'ADMITTED', claim_token = NULL, claim_expires_at_epoch_millis = NULL,"
                    + " timeout_deadline_at_epoch_millis = ?, updated_at_epoch_millis = ?"
                    + " WHERE tenant_id = ? AND id = ? AND status = 'QUEUED' AND EXISTS ("
                    + " SELECT 1 FROM pipeline_run r WHERE r.tenant_id = pipeline_stage_run.tenant_id"
                    + " AND r.id = pipeline_stage_run.run_id AND r.fencing_token = ?"
                    + " AND r.status IN ('QUEUED', 'RUNNING', 'PAUSED'))";
    private static final String FINISH_STAGE =
            "UPDATE pipeline_stage_run SET status = ?, error_code = ?, error_message = ?, reason = ?,"
                    + " ended_at_epoch_millis = ?, updated_at_epoch_millis = ?"
                    + " WHERE tenant_id = ? AND run_id = ? AND id = ?"
                    + " AND status IN (%s) AND EXISTS ("
                    + " SELECT 1 FROM pipeline_run r WHERE r.tenant_id = pipeline_stage_run.tenant_id"
                    + " AND r.id = pipeline_stage_run.run_id AND r.fencing_token = ?"
                    + " AND r.status IN ('QUEUED', 'RUNNING', 'PAUSED', 'CANCELLING'))";
    private static final String LINK_STAGE_TARGETS =
            "UPDATE pipeline_stage_run SET build_run_id = COALESCE(build_run_id, ?),"
                    + " release_batch_id = COALESCE(release_batch_id, ?),"
                    + " script_run_id = COALESCE(script_run_id, ?), command_run_id = COALESCE(command_run_id, ?),"
                    + " notification_delivery_id = COALESCE(notification_delivery_id, ?),"
                    + " runner_id = COALESCE(runner_id, ?), upstream_stage_run_id = COALESCE(upstream_stage_run_id, ?),"
                    + " updated_at_epoch_millis = ? WHERE tenant_id = ? AND id = ? AND EXISTS ("
                    + " SELECT 1 FROM pipeline_run r WHERE r.tenant_id = pipeline_stage_run.tenant_id"
                    + " AND r.id = pipeline_stage_run.run_id AND r.fencing_token = ?"
                    + " AND r.status IN ('QUEUED', 'RUNNING', 'PAUSED'))";
    private static final String LINK_STAGE_SUBRUN =
            "UPDATE pipeline_stage_run SET sub_run_id = COALESCE(sub_run_id, ?), updated_at_epoch_millis = ?"
                    + " WHERE tenant_id = ? AND id = ? AND EXISTS ("
                    + " SELECT 1 FROM pipeline_run r WHERE r.tenant_id = pipeline_stage_run.tenant_id"
                    + " AND r.id = pipeline_stage_run.run_id AND r.fencing_token = ?"
                    + " AND r.status IN ('QUEUED', 'RUNNING', 'PAUSED'))";
    private static final String REQUEST_STAGE_CANCEL =
            "UPDATE pipeline_stage_run SET cancel_requested_at_epoch_millis = ?, cancel_ack_token = ?,"
                    + " cancel_ack_result = 'PENDING', updated_at_epoch_millis = ?"
                    + " WHERE tenant_id = ? AND id = ? AND status = 'RUNNING'"
                    + " AND cancel_requested_at_epoch_millis IS NULL";
    private static final String RECORD_LATE_CANCEL_ACK =
            "UPDATE pipeline_stage_run SET cancel_ack_at_epoch_millis = ?, cancel_ack_result = ?,"
                    + " cancel_ack_token = COALESCE(cancel_ack_token, ?), updated_at_epoch_millis = ?"
                    + " WHERE tenant_id = ? AND run_id = ? AND id = ? AND attempt = ?"
                    + " AND cancel_ack_at_epoch_millis IS NULL"
                    + " AND (cancel_ack_token IS NULL OR cancel_ack_token = ?)"
                    + " AND (status IN ('SUCCEEDED','FAILED','SKIPPED','CANCELLED','PARTIAL','ABNORMAL')"
                    + " OR EXISTS (SELECT 1 FROM pipeline_run r WHERE r.tenant_id = pipeline_stage_run.tenant_id"
                    + " AND r.id = pipeline_stage_run.run_id AND r.status NOT IN ('QUEUED', 'RUNNING', 'PAUSED')))";
    private static final String ACKNOWLEDGE_STAGE_CANCEL = "UPDATE pipeline_stage_run SET status = CASE"
            + " WHEN ? AND ? THEN 'PARTIAL'"
            + " WHEN ? AND error_code = 'TIMEOUT' THEN 'FAILED'"
            + " WHEN ? THEN 'CANCELLED' ELSE 'ABNORMAL' END,"
            + " cancel_ack_at_epoch_millis = ?, cancel_ack_result = ?,"
            + " error_code = CASE WHEN ? AND (error_code IS NULL OR error_code <> 'TIMEOUT')"
            + " THEN NULL ELSE ? END,"
            + " ended_at_epoch_millis = ?, updated_at_epoch_millis = ?"
            + " WHERE tenant_id = ? AND run_id = ? AND id = ? AND attempt = ? AND cancel_ack_token = ?"
            + " AND status = 'RUNNING' AND cancel_ack_at_epoch_millis IS NULL";
    private static final String INSERT_LOG_CHUNK =
            "INSERT INTO pipeline_stage_log_chunk (tenant_id, id, run_id, stage_run_id, seq_start, seq_end,"
                    + " encoding, content, bytes, created_at_epoch_millis, attempt)"
                    + " SELECT ?, ?, ?, ?, ?, ?, ?, ?, ?, ?,"
                    + " (SELECT attempt FROM pipeline_stage_run s WHERE s.tenant_id = ? AND s.id = ?)"
                    + " FROM pipeline_run r WHERE r.tenant_id = ? AND r.id = ? AND r.fencing_token = ?"
                    + " AND r.status IN ('QUEUED', 'RUNNING', 'PAUSED', 'CANCELLING')";
    private static final String ADVANCE_LOG_CURSOR =
            "UPDATE pipeline_stage_run SET log_cursor = ?, log_bytes = log_bytes + ?, updated_at_epoch_millis = ?"
                    + " WHERE tenant_id = ? AND id = ? AND EXISTS (SELECT 1 FROM pipeline_run r"
                    + " WHERE r.tenant_id = pipeline_stage_run.tenant_id AND r.id = pipeline_stage_run.run_id"
                    + " AND r.fencing_token = ? AND r.status IN ('QUEUED', 'RUNNING', 'PAUSED', 'CANCELLING'))";
    private static final String ADVANCE_BUILD_LOG_CURSOR =
            "UPDATE pipeline_stage_run SET build_log_cursor = ?, updated_at_epoch_millis = ?"
                    + " WHERE tenant_id = ? AND id = ? AND EXISTS (SELECT 1 FROM pipeline_run r"
                    + " WHERE r.tenant_id = pipeline_stage_run.tenant_id AND r.id = pipeline_stage_run.run_id"
                    + " AND r.fencing_token = ? AND r.status IN ('QUEUED', 'RUNNING', 'PAUSED', 'CANCELLING'))";
    private static final String MARK_LOG_TRUNCATED =
            "UPDATE pipeline_stage_run SET log_truncated = TRUE, updated_at_epoch_millis = ?"
                    + " WHERE tenant_id = ? AND id = ? AND EXISTS (SELECT 1 FROM pipeline_run r"
                    + " WHERE r.tenant_id = pipeline_stage_run.tenant_id AND r.id = pipeline_stage_run.run_id"
                    + " AND r.fencing_token = ? AND r.status IN ('QUEUED', 'RUNNING', 'PAUSED', 'CANCELLING'))";
    private static final String SELECT_LOG_CHUNKS =
            "SELECT tenant_id, id, run_id, stage_run_id, seq_start, seq_end, encoding, content, bytes,"
                    + " created_at_epoch_millis, attempt FROM pipeline_stage_log_chunk WHERE tenant_id = ?"
                    + " AND stage_run_id = ?";
    private static final String DELETE_EXPIRED_LOG_CHUNKS =
            "DELETE FROM pipeline_stage_log_chunk WHERE created_at_epoch_millis < ?";
    private static final String SELECT_STAGE_RUNS = "SELECT " + STAGE_RUN_COLUMNS
            + " FROM pipeline_stage_run WHERE tenant_id = ? AND run_id = ?" + " ORDER BY created_at_epoch_millis, id";
    private static final String SELECT_DUE_STAGES =
            "SELECT " + STAGE_RUN_COLUMNS + " FROM pipeline_stage_run WHERE status = 'RUNNING'"
                    + " AND row_role = 'ATTEMPT'"
                    + " AND timeout_deadline_at_epoch_millis <= ? ORDER BY timeout_deadline_at_epoch_millis LIMIT 200";
    private static final String INSERT_STAGE = "INSERT INTO pipeline_stage_run (" + STAGE_RUN_COLUMNS + ") SELECT "
            + JdbcPipelineSql.placeholders(STAGE_RUN_COLUMNS.split(",").length)
            + " FROM pipeline_run r WHERE r.tenant_id = ? AND r.id = ? AND r.fencing_token = ?"
            + " AND r.status IN ('QUEUED', 'RUNNING', 'PAUSED', 'CANCELLING')";
    private static final String SELECT_STAGE_BY_ID =
            "SELECT " + STAGE_RUN_COLUMNS + " FROM pipeline_stage_run WHERE tenant_id = ? AND id = ?";
    private static final String SELECT_STAGE_BY_BUILD_RUN = "SELECT " + STAGE_RUN_COLUMNS + " FROM pipeline_stage_run"
            + " WHERE tenant_id = ? AND build_run_id = ? ORDER BY created_at_epoch_millis DESC LIMIT 1";
    private static final String QUEUE_STAGE =
            "UPDATE pipeline_stage_run SET queue_state = ?, queued_at_epoch_millis = ?,"
                    + " queue_expires_at_epoch_millis = ?, claim_token = ?, claim_expires_at_epoch_millis = ?,"
                    + " updated_at_epoch_millis = ? WHERE tenant_id = ? AND id = ? AND status = 'QUEUED'";
    private static final String WAIT_STAGE_APPROVAL = "UPDATE pipeline_stage_run SET status = 'WAITING_APPROVAL',"
            + " timeout_deadline_at_epoch_millis = ?, updated_at_epoch_millis = ?"
            + " WHERE tenant_id = ? AND run_id = ? AND id = ? AND status = 'RUNNING'"
            + " AND EXISTS (SELECT 1 FROM pipeline_run r WHERE r.tenant_id = pipeline_stage_run.tenant_id"
            + " AND r.id = pipeline_stage_run.run_id AND r.fencing_token = ?"
            + " AND r.status IN ('RUNNING','PAUSED'))";
    private static final String REQUEST_STAGE_TIMEOUT =
            "UPDATE pipeline_stage_run SET cancel_requested_at_epoch_millis = ?, cancel_ack_token = ?,"
                    + " cancel_ack_result = 'PENDING', error_code = 'TIMEOUT', updated_at_epoch_millis = ?"
                    + " WHERE tenant_id = ? AND id = ? AND status = 'RUNNING'"
                    + " AND cancel_requested_at_epoch_millis IS NULL";
    private static final String UPDATE_STAGE_AGGREGATE =
            "UPDATE pipeline_stage_run SET status = ?, error_code = ?, error_message = ?, reason = ?,"
                    + " current_attempt = ?, next_retry_at_epoch_millis = ?, last_failure_code = ?,"
                    + " outputs_json = ?, ended_at_epoch_millis = ?, queue_state = ?, updated_at_epoch_millis = ?"
                    + " WHERE tenant_id = ? AND id = ? AND row_role = 'AGGREGATE'";
    private static final String RESET_STAGE_FOR_RETRY =
            "UPDATE pipeline_stage_run SET status = ?, error_code = NULL, error_message = NULL, reason = NULL,"
                    + " next_retry_at_epoch_millis = ?, outputs_json = ?, ended_at_epoch_millis = NULL,"
                    + " queue_state = ?, updated_at_epoch_millis = ?"
                    + " WHERE tenant_id = ? AND run_id = ? AND id = ? AND row_role = 'AGGREGATE'"
                    + " AND status IN ('SUCCEEDED','FAILED','SKIPPED','CANCELLED','PARTIAL','ABNORMAL')"
                    + " AND EXISTS (SELECT 1 FROM pipeline_run r WHERE r.tenant_id = pipeline_stage_run.tenant_id"
                    + " AND r.id = pipeline_stage_run.run_id AND r.fencing_token = ?"
                    + " AND r.status IN ('QUEUED','RUNNING','PAUSED'))";
    private static final String SET_STAGE_INSTANCE_PLAN =
            "UPDATE pipeline_stage_run SET matrix_values_json = ?, updated_at_epoch_millis = ?"
                    + " WHERE tenant_id = ? AND id = ? AND row_role = 'AGGREGATE'";
    private static final String SET_STAGE_GRAPH_STATE =
            "UPDATE pipeline_stage_run SET condition_result = ?, join_result = ?, updated_at_epoch_millis = ?"
                    + " WHERE tenant_id = ? AND id = ?";
    private static final String SET_STAGE_OUTPUTS =
            "UPDATE pipeline_stage_run SET outputs_json = ?, updated_at_epoch_millis = ?"
                    + " WHERE tenant_id = ? AND id = ?";
    private static final String SET_STAGE_OUTPUTS_IF_ACTIVE =
            "UPDATE pipeline_stage_run SET outputs_json = ?, updated_at_epoch_millis = ?"
                    + " WHERE tenant_id = ? AND run_id = ? AND id = ? AND status IN ('QUEUED','RUNNING')"
                    + " AND EXISTS (SELECT 1 FROM pipeline_run r WHERE r.tenant_id = pipeline_stage_run.tenant_id"
                    + " AND r.id = pipeline_stage_run.run_id AND r.fencing_token = ?"
                    + " AND r.status IN ('QUEUED','RUNNING','PAUSED','CANCELLING'))";
    private static final String SELECT_STAGE_SNAPSHOT =
            "SELECT definition_snapshot_json FROM pipeline_run WHERE tenant_id = ? AND id = ?";
    private static final String SET_RUN_OUTPUTS =
            "UPDATE pipeline_run SET outputs_json = ?, updated_at_epoch_millis = ?"
                    + " WHERE tenant_id = ? AND id = ? AND status IN ('QUEUED','RUNNING','PAUSED','CANCELLING')";
    private static final RowMapper<PipelineStageRun> STAGE_RUN_MAPPER = JdbcPipelineRows::mapStageRun;
    private static final RowMapper<PipelineStageLogChunk> CHUNK_MAPPER = JdbcPipelineRows::mapChunk;

    public List<PipelineStageRun> stages(UUID tenantId, UUID runId) {
        return jdbc.query(SELECT_STAGE_RUNS, STAGE_RUN_MAPPER, tenantId.toString(), runId.toString());
    }

    public List<PipelineStageSnapshot> runStageSnapshots(UUID tenantId, UUID runId) {
        List<String> snapshots =
                jdbc.queryForList(SELECT_STAGE_SNAPSHOT, String.class, tenantId.toString(), runId.toString());
        if (snapshots.isEmpty()) {
            return List.of();
        }
        try {
            PipelineDefinitionSnapshot snapshot =
                    mapper.readValue(snapshots.getFirst(), PipelineDefinitionSnapshot.class);
            return snapshot.stages();
        } catch (JacksonException invalid) {
            throw new IllegalStateException("pipeline definition snapshot is invalid", invalid);
        }
    }

    public PipelineStageSnapshot stageSnapshot(UUID tenantId, UUID runId, String stageKey) {
        return runStageSnapshots(tenantId, runId).stream()
                .filter(stage -> stage.stageKey().equals(stageKey))
                .findFirst()
                .orElse(null);
    }

    public Optional<PipelineStageRun> findStage(UUID tenantId, UUID stageRunId) {
        return jdbc.query(SELECT_STAGE_BY_ID, STAGE_RUN_MAPPER, tenantId.toString(), stageRunId.toString()).stream()
                .findFirst();
    }

    public Optional<PipelineStageRun> findStageByBuildRun(UUID tenantId, UUID buildRunId) {
        return jdbc
                .query(SELECT_STAGE_BY_BUILD_RUN, STAGE_RUN_MAPPER, tenantId.toString(), buildRunId.toString())
                .stream()
                .findFirst();
    }

    public Optional<PipelineStageRun> findStageByCommandId(UUID tenantId, String commandId) {
        return jdbc
                .query(
                        "SELECT " + STAGE_RUN_COLUMNS_QUALIFIED + " FROM pipeline_stage_run s"
                                + " JOIN command_run c ON c.tenant_id = s.tenant_id AND c.id = s.command_run_id"
                                + " WHERE s.tenant_id = ? AND c.command_id = ?"
                                + " ORDER BY s.created_at_epoch_millis DESC LIMIT 1",
                        STAGE_RUN_MAPPER,
                        tenantId.toString(),
                        commandId)
                .stream()
                .findFirst();
    }

    public void createStage(PipelineStageRun stage, long runToken) {
        int inserted = jdbc.update(
                INSERT_STAGE,
                stage.tenantId().toString(),
                stage.id().toString(),
                stage.runId().toString(),
                JdbcPipelineSql.uuid(stage.stageDefinitionId()),
                stage.stageKey(),
                stage.attempt(),
                stage.targetKey(),
                stage.targetKind() == null ? null : stage.targetKind().name(),
                JdbcPipelineSql.uuid(stage.targetId()),
                stage.status().name(),
                stage.configVersion(),
                stage.configJson(),
                stage.resolvedConfigJson(),
                JdbcPipelineSql.uuid(stage.upstreamStageRunId()),
                JdbcPipelineSql.uuid(stage.buildRunId()),
                JdbcPipelineSql.uuid(stage.releaseBatchId()),
                JdbcPipelineSql.uuid(stage.scriptRunId()),
                JdbcPipelineSql.uuid(stage.commandRunId()),
                JdbcPipelineSql.uuid(stage.notificationDeliveryId()),
                JdbcPipelineSql.uuid(stage.runnerId()),
                stage.logCursor(),
                stage.logBytes(),
                stage.buildLogCursor(),
                stage.logTruncated(),
                stage.artifactCount(),
                stage.errorCode(),
                stage.errorMessage(),
                stage.reason(),
                JdbcPipelineSql.instant(stage.timeoutDeadlineAt()),
                JdbcPipelineSql.instant(stage.cancelRequestedAt()),
                stage.cancelAckToken(),
                JdbcPipelineSql.instant(stage.cancelAckAt()),
                stage.cancelAckResult() == null ? null : stage.cancelAckResult().name(),
                JdbcPipelineSql.instant(stage.startedAt()),
                JdbcPipelineSql.instant(stage.endedAt()),
                stage.createdAt().toEpochMilli(),
                stage.updatedAt().toEpochMilli(),
                null,
                stage.execution().instanceKey(),
                stage.execution().instanceIndex(),
                stage.execution().matrixValuesJson(),
                stage.execution().maxAttempts(),
                stage.execution().currentAttempt(),
                JdbcPipelineSql.instant(stage.execution().nextRetryAt()),
                stage.execution().lastFailureCode(),
                stage.execution().rowRole().name(),
                JdbcPipelineSql.uuid(stage.execution().aggregateStageRunId()),
                JdbcPipelineSql.uuid(stage.execution().parentStageRunId()),
                JdbcPipelineSql.uuid(stage.execution().subRunId()),
                stage.execution().conditionResult(),
                stage.execution().joinResult(),
                stage.execution().outputsJson(),
                stage.execution().concurrencyKey(),
                stage.execution().queueState().name(),
                stage.execution().priority(),
                JdbcPipelineSql.instant(stage.execution().queuedAt()),
                JdbcPipelineSql.instant(stage.execution().queueExpiresAt()),
                stage.execution().claimToken(),
                JdbcPipelineSql.instant(stage.execution().claimExpiresAt()),
                stage.tenantId().toString(),
                stage.runId().toString(),
                runToken);
        if (inserted != 1) {
            throw new PipelineConflictException("stale pipeline lease cannot create a stage", null);
        }
    }

    public boolean startStage(UUID tenantId, UUID stageRunId, long runToken, Instant startedAt, Instant deadline) {
        return jdbc.update(
                        START_STAGE,
                        startedAt.toEpochMilli(),
                        deadline.toEpochMilli(),
                        startedAt.toEpochMilli(),
                        tenantId.toString(),
                        stageRunId.toString(),
                        runToken)
                == 1;
    }

    public boolean queueStage(
            UUID tenantId,
            UUID stageRunId,
            PipelineQueueState state,
            Instant queuedAt,
            Instant expiresAt,
            String claimToken,
            Instant claimExpiresAt,
            Instant now) {
        return jdbc.update(
                        QUEUE_STAGE,
                        state.name(),
                        JdbcPipelineSql.instant(queuedAt),
                        JdbcPipelineSql.instant(expiresAt),
                        claimToken,
                        JdbcPipelineSql.instant(claimExpiresAt),
                        now.toEpochMilli(),
                        tenantId.toString(),
                        stageRunId.toString())
                == 1;
    }

    public boolean waitStageApproval(
            UUID tenantId, UUID runId, UUID stageRunId, long token, Instant approvalDeadline, Instant now) {
        boolean waiting = jdbc.update(
                        WAIT_STAGE_APPROVAL,
                        approvalDeadline.toEpochMilli(),
                        now.toEpochMilli(),
                        tenantId.toString(),
                        runId.toString(),
                        stageRunId.toString(),
                        token)
                == 1;
        if (waiting) {
            mirrorAttemptToAggregate(tenantId, stageRunId, now);
        }
        return waiting;
    }

    public boolean requestStageTimeout(UUID tenantId, UUID stageRunId, String ackToken, Instant now) {
        return jdbc.update(
                        REQUEST_STAGE_TIMEOUT,
                        now.toEpochMilli(),
                        ackToken,
                        now.toEpochMilli(),
                        tenantId.toString(),
                        stageRunId.toString())
                == 1;
    }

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
        return jdbc.update(
                        UPDATE_STAGE_AGGREGATE,
                        status.name(),
                        errorCode,
                        errorMessage,
                        reason,
                        currentAttempt,
                        JdbcPipelineSql.instant(nextRetryAt),
                        lastFailureCode,
                        outputsJson,
                        JdbcPipelineSql.instant(endedAt),
                        status == PipelineStageStatus.QUEUED
                                ? PipelineQueueState.WAITING.name()
                                : status == PipelineStageStatus.RUNNING ? PipelineQueueState.ADMITTED.name() : null,
                        now.toEpochMilli(),
                        tenantId.toString(),
                        aggregateStageRunId.toString())
                == 1;
    }

    public boolean setStageGraphState(
            UUID tenantId, UUID stageRunId, String conditionResult, String joinResult, Instant now) {
        return jdbc.update(
                        SET_STAGE_GRAPH_STATE,
                        conditionResult,
                        joinResult,
                        now.toEpochMilli(),
                        tenantId.toString(),
                        stageRunId.toString())
                == 1;
    }

    public boolean resetStageForRetry(
            UUID tenantId,
            UUID runId,
            UUID stageRunId,
            long runToken,
            PipelineStageStatus status,
            Instant nextRetryAt,
            String outputsJson,
            Instant now) {
        return jdbc.update(
                        RESET_STAGE_FOR_RETRY,
                        status.name(),
                        JdbcPipelineSql.instant(nextRetryAt),
                        outputsJson,
                        status == PipelineStageStatus.QUEUED ? PipelineQueueState.WAITING.name() : null,
                        now.toEpochMilli(),
                        tenantId.toString(),
                        runId.toString(),
                        stageRunId.toString(),
                        runToken)
                == 1;
    }

    public boolean setStageInstancePlan(UUID tenantId, UUID stageRunId, String instancePlanJson, Instant now) {
        return jdbc.update(
                        SET_STAGE_INSTANCE_PLAN,
                        instancePlanJson,
                        now.toEpochMilli(),
                        tenantId.toString(),
                        stageRunId.toString())
                == 1;
    }

    public boolean setStageOutputs(UUID tenantId, UUID stageRunId, String outputsJson, Instant now) {
        return jdbc.update(
                        SET_STAGE_OUTPUTS, outputsJson, now.toEpochMilli(), tenantId.toString(), stageRunId.toString())
                == 1;
    }

    public boolean setStageOutputsIfActive(
            UUID tenantId, UUID runId, UUID stageRunId, long runToken, String outputsJson, Instant now) {
        return jdbc.update(
                        SET_STAGE_OUTPUTS_IF_ACTIVE,
                        outputsJson,
                        now.toEpochMilli(),
                        tenantId.toString(),
                        runId.toString(),
                        stageRunId.toString(),
                        runToken)
                == 1;
    }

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
        // The allowed table is enforced here, not only in the caller that loaded the row first: a stale
        // executor must not be able to move a terminal stage, or a SKIPPED one, to a status the state machine
        // never allows. An empty source set means the target is not a finish destination at all.
        List<String> sources = PipelineState.stageSourcesFor(status).stream()
                .map(Enum::name)
                .sorted()
                .toList();
        if (sources.isEmpty()) {
            return false;
        }
        List<Object> args = new ArrayList<>();
        args.add(status.name());
        args.add(errorCode);
        args.add(errorMessage);
        args.add(reason);
        args.add(endedAt.toEpochMilli());
        args.add(endedAt.toEpochMilli());
        args.add(tenantId.toString());
        args.add(runId.toString());
        args.add(stageRunId.toString());
        args.addAll(sources);
        args.add(runToken);
        boolean written =
                jdbc.update(FINISH_STAGE.formatted(JdbcPipelineSql.placeholders(sources.size())), args.toArray()) == 1;
        if (written) {
            mirrorAttemptToAggregate(tenantId, stageRunId, endedAt);
        }
        return written;
    }

    void mirrorAttemptToAggregate(UUID tenantId, UUID stageRunId, Instant at) {
        PipelineStageRun attempt = findStage(tenantId, stageRunId).orElseThrow();
        if (attempt.rowRole() != PipelineStageRowRole.ATTEMPT || attempt.aggregateStageRunId() == null) {
            return;
        }
        updateStageAggregate(
                tenantId,
                attempt.aggregateStageRunId(),
                attempt.status(),
                attempt.errorCode(),
                attempt.errorMessage(),
                attempt.reason(),
                attempt.currentAttempt(),
                null,
                attempt.errorCode(),
                attempt.execution().outputsJson(),
                attempt.endedAt(),
                at);
    }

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
        return jdbc.update(
                        LINK_STAGE_TARGETS,
                        JdbcPipelineSql.uuid(buildRunId),
                        JdbcPipelineSql.uuid(releaseBatchId),
                        JdbcPipelineSql.uuid(scriptRunId),
                        JdbcPipelineSql.uuid(commandRunId),
                        JdbcPipelineSql.uuid(notificationDeliveryId),
                        JdbcPipelineSql.uuid(runnerId),
                        JdbcPipelineSql.uuid(upstreamStageRunId),
                        at.toEpochMilli(),
                        tenantId.toString(),
                        stageRunId.toString(),
                        runToken)
                == 1;
    }

    public boolean linkStageSubRun(UUID tenantId, UUID stageRunId, long runToken, UUID subRunId, Instant at) {
        return jdbc.update(
                        LINK_STAGE_SUBRUN,
                        JdbcPipelineSql.uuid(subRunId),
                        at.toEpochMilli(),
                        tenantId.toString(),
                        stageRunId.toString(),
                        runToken)
                == 1;
    }

    public boolean requestStageCancel(UUID tenantId, UUID stageRunId, String ackToken, Instant requestedAt) {
        return jdbc.update(
                        REQUEST_STAGE_CANCEL,
                        requestedAt.toEpochMilli(),
                        ackToken,
                        requestedAt.toEpochMilli(),
                        tenantId.toString(),
                        stageRunId.toString())
                == 1;
    }

    public boolean recordLateCancelAck(
            UUID tenantId,
            UUID runId,
            UUID stageRunId,
            int attempt,
            String ackToken,
            PipelineCancelResult result,
            Instant at) {
        return jdbc.update(
                        RECORD_LATE_CANCEL_ACK,
                        at.toEpochMilli(),
                        result.name(),
                        ackToken,
                        at.toEpochMilli(),
                        tenantId.toString(),
                        runId.toString(),
                        stageRunId.toString(),
                        attempt,
                        ackToken)
                == 1;
    }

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
        boolean clean = descendantsExited
                && (result == PipelineCancelResult.EXITED || result == PipelineCancelResult.ALREADY_EXITED);
        String errorCode = clean
                ? null
                : !descendantsExited || result == PipelineCancelResult.TIMEOUT
                        ? "CANCEL_TIMEOUT"
                        : "CANCEL_" + result.name();
        boolean written = jdbc.update(
                        ACKNOWLEDGE_STAGE_CANCEL,
                        clean,
                        releasePartial,
                        clean,
                        clean,
                        at.toEpochMilli(),
                        result.name(),
                        clean,
                        clean ? "TIMEOUT" : errorCode,
                        at.toEpochMilli(),
                        at.toEpochMilli(),
                        tenantId.toString(),
                        runId.toString(),
                        stageRunId.toString(),
                        attempt,
                        ackToken)
                == 1;
        if (written) {
            mirrorAttemptToAggregate(tenantId, stageRunId, at);
        }
        return written;
    }

    public List<PipelineStageRun> dueStages(Instant now) {
        return jdbc.query(SELECT_DUE_STAGES, STAGE_RUN_MAPPER, now.toEpochMilli());
    }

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
        int inserted = jdbc.update(
                INSERT_LOG_CHUNK,
                tenantId.toString(),
                UUID.randomUUID().toString(),
                runId.toString(),
                stageRunId.toString(),
                seqStart,
                seqEnd,
                PipelineLogEncoding.IDENTITY.name(),
                content,
                bytes,
                at.toEpochMilli(),
                tenantId.toString(),
                stageRunId.toString(),
                tenantId.toString(),
                runId.toString(),
                runToken);
        if (inserted != 1) {
            throw new PipelineConflictException("stale pipeline lease cannot append a log", null);
        }
        int updated = jdbc.update(
                ADVANCE_LOG_CURSOR,
                seqEnd + 1,
                bytes,
                at.toEpochMilli(),
                tenantId.toString(),
                stageRunId.toString(),
                runToken);
        if (updated != 1) {
            throw new PipelineConflictException("stale pipeline lease cannot advance a log cursor", null);
        }
    }

    public boolean updateBuildLogCursor(UUID tenantId, UUID stageRunId, long runToken, long cursor, Instant at) {
        return jdbc.update(
                        ADVANCE_BUILD_LOG_CURSOR,
                        cursor,
                        at.toEpochMilli(),
                        tenantId.toString(),
                        stageRunId.toString(),
                        runToken)
                == 1;
    }

    public boolean markLogTruncated(UUID tenantId, UUID stageRunId, long runToken, Instant at) {
        return jdbc.update(MARK_LOG_TRUNCATED, at.toEpochMilli(), tenantId.toString(), stageRunId.toString(), runToken)
                == 1;
    }

    public List<PipelineStageLogChunk> logs(UUID tenantId, UUID stageRunId, Integer attempt, long afterSeq, int limit) {
        String sql = SELECT_LOG_CHUNKS;
        List<Object> args = new ArrayList<>();
        args.add(tenantId.toString());
        args.add(stageRunId.toString());
        if (attempt != null) {
            sql += " AND attempt = ?";
            args.add(attempt);
        }
        sql += " AND seq_end >= ? ORDER BY seq_start LIMIT ?";
        args.add(afterSeq);
        args.add(limit);
        return jdbc.query(sql, CHUNK_MAPPER, args.toArray());
    }

    public int collectLogs(Instant before) {
        return jdbc.update(DELETE_EXPIRED_LOG_CHUNKS, before.toEpochMilli());
    }

    boolean setRunOutputs(UUID tenantId, UUID runId, String outputsJson, Instant now) {
        return jdbc.update(SET_RUN_OUTPUTS, outputsJson, now.toEpochMilli(), tenantId.toString(), runId.toString())
                == 1;
    }
}
