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

import com.lightningpom.pipeline.core.pipeline.PipelineStageLogChunk;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageSnapshot;
import com.lightningpom.platform.infra.jdbc.DatabaseVendor;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.ObjectMapper;

/**
 * The stage half of the pipeline store: the persisted state machine, its aggregates and outputs, sub-run links,
 * cancel bookkeeping, and the append-only log with its read cursors.
 *
 * <p>Split out of {@link JdbcPipelineStore}; every statement is verbatim from there. The method bodies live in
 * {@link PipelineStageStoreQueries}, {@link PipelineStageStoreCommands} and {@link PipelineStageStoreEvents};
 * the SQL constants stay declared here so the tenant-scope inventory keeps reading them from this class.
 */
final class JdbcPipelineStageStore extends PipelineStageStoreOperations {

    JdbcPipelineStageStore(JdbcTemplate jdbc, DatabaseVendor vendor, ObjectMapper mapper) {
        super(jdbc, mapper);
    }

    static final String STAGE_RUN_COLUMNS =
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
    static final String STAGE_RUN_COLUMNS_QUALIFIED = "s." + STAGE_RUN_COLUMNS.replace(", ", ", s.");
    static final String START_STAGE = "UPDATE pipeline_stage_run SET status = 'RUNNING', started_at_epoch_millis = ?,"
            + " queue_state = 'ADMITTED', claim_token = NULL, claim_expires_at_epoch_millis = NULL,"
            + " timeout_deadline_at_epoch_millis = ?, updated_at_epoch_millis = ?"
            + " WHERE tenant_id = ? AND id = ? AND status = 'QUEUED' AND EXISTS ("
            + " SELECT 1 FROM pipeline_run r WHERE r.tenant_id = pipeline_stage_run.tenant_id"
            + " AND r.id = pipeline_stage_run.run_id AND r.fencing_token = ?"
            + " AND r.status IN ('QUEUED', 'RUNNING', 'PAUSED'))";
    static final String FINISH_STAGE =
            "UPDATE pipeline_stage_run SET status = ?, error_code = ?, error_message = ?, reason = ?,"
                    + " ended_at_epoch_millis = ?, updated_at_epoch_millis = ?"
                    + " WHERE tenant_id = ? AND run_id = ? AND id = ?"
                    + " AND status IN (%s) AND EXISTS ("
                    + " SELECT 1 FROM pipeline_run r WHERE r.tenant_id = pipeline_stage_run.tenant_id"
                    + " AND r.id = pipeline_stage_run.run_id AND r.fencing_token = ?"
                    + " AND r.status IN ('QUEUED', 'RUNNING', 'PAUSED', 'CANCELLING'))";
    static final String LINK_STAGE_TARGETS = "UPDATE pipeline_stage_run SET build_run_id = COALESCE(build_run_id, ?),"
            + " release_batch_id = COALESCE(release_batch_id, ?),"
            + " script_run_id = COALESCE(script_run_id, ?), command_run_id = COALESCE(command_run_id, ?),"
            + " notification_delivery_id = COALESCE(notification_delivery_id, ?),"
            + " runner_id = COALESCE(runner_id, ?), upstream_stage_run_id = COALESCE(upstream_stage_run_id, ?),"
            + " updated_at_epoch_millis = ? WHERE tenant_id = ? AND id = ? AND EXISTS ("
            + " SELECT 1 FROM pipeline_run r WHERE r.tenant_id = pipeline_stage_run.tenant_id"
            + " AND r.id = pipeline_stage_run.run_id AND r.fencing_token = ?"
            + " AND r.status IN ('QUEUED', 'RUNNING', 'PAUSED'))";
    static final String LINK_STAGE_SUBRUN =
            "UPDATE pipeline_stage_run SET sub_run_id = COALESCE(sub_run_id, ?), updated_at_epoch_millis = ?"
                    + " WHERE tenant_id = ? AND id = ? AND EXISTS ("
                    + " SELECT 1 FROM pipeline_run r WHERE r.tenant_id = pipeline_stage_run.tenant_id"
                    + " AND r.id = pipeline_stage_run.run_id AND r.fencing_token = ?"
                    + " AND r.status IN ('QUEUED', 'RUNNING', 'PAUSED'))";
    static final String REQUEST_STAGE_CANCEL =
            "UPDATE pipeline_stage_run SET cancel_requested_at_epoch_millis = ?, cancel_ack_token = ?,"
                    + " cancel_ack_result = 'PENDING', updated_at_epoch_millis = ?"
                    + " WHERE tenant_id = ? AND id = ? AND status = 'RUNNING'"
                    + " AND cancel_requested_at_epoch_millis IS NULL";
    static final String RECORD_LATE_CANCEL_ACK =
            "UPDATE pipeline_stage_run SET cancel_ack_at_epoch_millis = ?, cancel_ack_result = ?,"
                    + " cancel_ack_token = COALESCE(cancel_ack_token, ?), updated_at_epoch_millis = ?"
                    + " WHERE tenant_id = ? AND run_id = ? AND id = ? AND attempt = ?"
                    + " AND cancel_ack_at_epoch_millis IS NULL"
                    + " AND (cancel_ack_token IS NULL OR cancel_ack_token = ?)"
                    + " AND (status IN ('SUCCEEDED','FAILED','SKIPPED','CANCELLED','PARTIAL','ABNORMAL')"
                    + " OR EXISTS (SELECT 1 FROM pipeline_run r WHERE r.tenant_id = pipeline_stage_run.tenant_id"
                    + " AND r.id = pipeline_stage_run.run_id AND r.status NOT IN ('QUEUED', 'RUNNING', 'PAUSED')))";
    static final String ACKNOWLEDGE_STAGE_CANCEL = "UPDATE pipeline_stage_run SET status = CASE"
            + " WHEN ? AND ? THEN 'PARTIAL'"
            + " WHEN ? AND error_code = 'TIMEOUT' THEN 'FAILED'"
            + " WHEN ? THEN 'CANCELLED' ELSE 'ABNORMAL' END,"
            + " cancel_ack_at_epoch_millis = ?, cancel_ack_result = ?,"
            + " error_code = CASE WHEN ? AND (error_code IS NULL OR error_code <> 'TIMEOUT')"
            + " THEN NULL ELSE ? END,"
            + " ended_at_epoch_millis = ?, updated_at_epoch_millis = ?"
            + " WHERE tenant_id = ? AND run_id = ? AND id = ? AND attempt = ? AND cancel_ack_token = ?"
            + " AND status = 'RUNNING' AND cancel_ack_at_epoch_millis IS NULL";
    static final String INSERT_LOG_CHUNK =
            "INSERT INTO pipeline_stage_log_chunk (tenant_id, id, run_id, stage_run_id, seq_start, seq_end,"
                    + " encoding, content, bytes, created_at_epoch_millis, attempt)"
                    + " SELECT ?, ?, ?, ?, ?, ?, ?, ?, ?, ?,"
                    + " (SELECT attempt FROM pipeline_stage_run s WHERE s.tenant_id = ? AND s.id = ?)"
                    + " FROM pipeline_run r WHERE r.tenant_id = ? AND r.id = ? AND r.fencing_token = ?"
                    + " AND r.status IN ('QUEUED', 'RUNNING', 'PAUSED', 'CANCELLING')";
    static final String ADVANCE_LOG_CURSOR =
            "UPDATE pipeline_stage_run SET log_cursor = ?, log_bytes = log_bytes + ?, updated_at_epoch_millis = ?"
                    + " WHERE tenant_id = ? AND id = ? AND EXISTS (SELECT 1 FROM pipeline_run r"
                    + " WHERE r.tenant_id = pipeline_stage_run.tenant_id AND r.id = pipeline_stage_run.run_id"
                    + " AND r.fencing_token = ? AND r.status IN ('QUEUED', 'RUNNING', 'PAUSED', 'CANCELLING'))";
    static final String ADVANCE_BUILD_LOG_CURSOR =
            "UPDATE pipeline_stage_run SET build_log_cursor = ?, updated_at_epoch_millis = ?"
                    + " WHERE tenant_id = ? AND id = ? AND EXISTS (SELECT 1 FROM pipeline_run r"
                    + " WHERE r.tenant_id = pipeline_stage_run.tenant_id AND r.id = pipeline_stage_run.run_id"
                    + " AND r.fencing_token = ? AND r.status IN ('QUEUED', 'RUNNING', 'PAUSED', 'CANCELLING'))";
    static final String MARK_LOG_TRUNCATED =
            "UPDATE pipeline_stage_run SET log_truncated = TRUE, updated_at_epoch_millis = ?"
                    + " WHERE tenant_id = ? AND id = ? AND EXISTS (SELECT 1 FROM pipeline_run r"
                    + " WHERE r.tenant_id = pipeline_stage_run.tenant_id AND r.id = pipeline_stage_run.run_id"
                    + " AND r.fencing_token = ? AND r.status IN ('QUEUED', 'RUNNING', 'PAUSED', 'CANCELLING'))";
    static final String SELECT_LOG_CHUNKS =
            "SELECT tenant_id, id, run_id, stage_run_id, seq_start, seq_end, encoding, content, bytes,"
                    + " created_at_epoch_millis, attempt FROM pipeline_stage_log_chunk WHERE tenant_id = ?"
                    + " AND stage_run_id = ?";
    static final String DELETE_EXPIRED_LOG_CHUNKS =
            "DELETE FROM pipeline_stage_log_chunk WHERE created_at_epoch_millis < ?";
    static final String SELECT_STAGE_RUNS = "SELECT " + STAGE_RUN_COLUMNS
            + " FROM pipeline_stage_run WHERE tenant_id = ? AND run_id = ?" + " ORDER BY created_at_epoch_millis, id";
    static final String SELECT_DUE_STAGES =
            "SELECT " + STAGE_RUN_COLUMNS + " FROM pipeline_stage_run WHERE status = 'RUNNING'"
                    + " AND row_role = 'ATTEMPT'"
                    + " AND timeout_deadline_at_epoch_millis <= ? ORDER BY timeout_deadline_at_epoch_millis LIMIT 200";
    static final String INSERT_STAGE = "INSERT INTO pipeline_stage_run (" + STAGE_RUN_COLUMNS + ") SELECT "
            + JdbcPipelineSql.placeholders(STAGE_RUN_COLUMNS.split(",").length)
            + " FROM pipeline_run r WHERE r.tenant_id = ? AND r.id = ? AND r.fencing_token = ?"
            + " AND r.status IN ('QUEUED', 'RUNNING', 'PAUSED', 'CANCELLING')";
    static final String SELECT_STAGE_BY_ID =
            "SELECT " + STAGE_RUN_COLUMNS + " FROM pipeline_stage_run WHERE tenant_id = ? AND id = ?";
    static final String SELECT_STAGE_BY_BUILD_RUN = "SELECT " + STAGE_RUN_COLUMNS + " FROM pipeline_stage_run"
            + " WHERE tenant_id = ? AND build_run_id = ? ORDER BY created_at_epoch_millis DESC LIMIT 1";
    static final String QUEUE_STAGE = "UPDATE pipeline_stage_run SET queue_state = ?, queued_at_epoch_millis = ?,"
            + " queue_expires_at_epoch_millis = ?, claim_token = ?, claim_expires_at_epoch_millis = ?,"
            + " updated_at_epoch_millis = ? WHERE tenant_id = ? AND id = ? AND status = 'QUEUED'";
    static final String WAIT_STAGE_APPROVAL = "UPDATE pipeline_stage_run SET status = 'WAITING_APPROVAL',"
            + " timeout_deadline_at_epoch_millis = ?, updated_at_epoch_millis = ?"
            + " WHERE tenant_id = ? AND run_id = ? AND id = ? AND status = 'RUNNING'"
            + " AND EXISTS (SELECT 1 FROM pipeline_run r WHERE r.tenant_id = pipeline_stage_run.tenant_id"
            + " AND r.id = pipeline_stage_run.run_id AND r.fencing_token = ?"
            + " AND r.status IN ('RUNNING','PAUSED'))";
    static final String REQUEST_STAGE_TIMEOUT =
            "UPDATE pipeline_stage_run SET cancel_requested_at_epoch_millis = ?, cancel_ack_token = ?,"
                    + " cancel_ack_result = 'PENDING', error_code = 'TIMEOUT', updated_at_epoch_millis = ?"
                    + " WHERE tenant_id = ? AND id = ? AND status = 'RUNNING'"
                    + " AND cancel_requested_at_epoch_millis IS NULL";
    static final String UPDATE_STAGE_AGGREGATE =
            "UPDATE pipeline_stage_run SET status = ?, error_code = ?, error_message = ?, reason = ?,"
                    + " current_attempt = ?, next_retry_at_epoch_millis = ?, last_failure_code = ?,"
                    + " outputs_json = ?, ended_at_epoch_millis = ?, queue_state = ?, updated_at_epoch_millis = ?"
                    + " WHERE tenant_id = ? AND id = ? AND row_role = 'AGGREGATE'";
    static final String RESET_STAGE_FOR_RETRY =
            "UPDATE pipeline_stage_run SET status = ?, error_code = NULL, error_message = NULL, reason = NULL,"
                    + " next_retry_at_epoch_millis = ?, outputs_json = ?, ended_at_epoch_millis = NULL,"
                    + " queue_state = ?, updated_at_epoch_millis = ?"
                    + " WHERE tenant_id = ? AND run_id = ? AND id = ? AND row_role = 'AGGREGATE'"
                    + " AND status IN ('SUCCEEDED','FAILED','SKIPPED','CANCELLED','PARTIAL','ABNORMAL')"
                    + " AND EXISTS (SELECT 1 FROM pipeline_run r WHERE r.tenant_id = pipeline_stage_run.tenant_id"
                    + " AND r.id = pipeline_stage_run.run_id AND r.fencing_token = ?"
                    + " AND r.status IN ('QUEUED','RUNNING','PAUSED'))";
    static final String SET_STAGE_INSTANCE_PLAN =
            "UPDATE pipeline_stage_run SET matrix_values_json = ?, updated_at_epoch_millis = ?"
                    + " WHERE tenant_id = ? AND id = ? AND row_role = 'AGGREGATE'";
    static final String SET_STAGE_GRAPH_STATE =
            "UPDATE pipeline_stage_run SET condition_result = ?, join_result = ?, updated_at_epoch_millis = ?"
                    + " WHERE tenant_id = ? AND id = ?";
    static final String SET_STAGE_OUTPUTS =
            "UPDATE pipeline_stage_run SET outputs_json = ?, updated_at_epoch_millis = ?"
                    + " WHERE tenant_id = ? AND id = ?";
    static final String SET_STAGE_OUTPUTS_IF_ACTIVE =
            "UPDATE pipeline_stage_run SET outputs_json = ?, updated_at_epoch_millis = ?"
                    + " WHERE tenant_id = ? AND run_id = ? AND id = ? AND status IN ('QUEUED','RUNNING')"
                    + " AND EXISTS (SELECT 1 FROM pipeline_run r WHERE r.tenant_id = pipeline_stage_run.tenant_id"
                    + " AND r.id = pipeline_stage_run.run_id AND r.fencing_token = ?"
                    + " AND r.status IN ('QUEUED','RUNNING','PAUSED','CANCELLING'))";
    static final String SELECT_STAGE_SNAPSHOT =
            "SELECT definition_snapshot_json FROM pipeline_run WHERE tenant_id = ? AND id = ?";
    static final String SET_RUN_OUTPUTS = "UPDATE pipeline_run SET outputs_json = ?, updated_at_epoch_millis = ?"
            + " WHERE tenant_id = ? AND id = ? AND status IN ('QUEUED','RUNNING','PAUSED','CANCELLING')";

    public List<PipelineStageRun> stages(UUID tenantId, UUID runId) {
        return queries.stages(tenantId, runId);
    }

    public List<PipelineStageSnapshot> runStageSnapshots(UUID tenantId, UUID runId) {
        return queries.runStageSnapshots(tenantId, runId);
    }

    public PipelineStageSnapshot stageSnapshot(UUID tenantId, UUID runId, String stageKey) {
        return queries.stageSnapshot(tenantId, runId, stageKey);
    }

    public Optional<PipelineStageRun> findStage(UUID tenantId, UUID stageRunId) {
        return queries.findStage(tenantId, stageRunId);
    }

    public Optional<PipelineStageRun> findStageByBuildRun(UUID tenantId, UUID buildRunId) {
        return queries.findStageByBuildRun(tenantId, buildRunId);
    }

    public Optional<PipelineStageRun> findStageByCommandId(UUID tenantId, String commandId) {
        return queries.findStageByCommandId(tenantId, commandId);
    }

    public List<PipelineStageRun> dueStages(Instant now) {
        return queries.dueStages(now);
    }

    public List<PipelineStageLogChunk> logs(UUID tenantId, UUID stageRunId, Integer attempt, long afterSeq, int limit) {
        return queries.logs(tenantId, stageRunId, attempt, afterSeq, limit);
    }
}
