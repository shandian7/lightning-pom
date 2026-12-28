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

import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.pipeline.PipelineRunStatus;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinition;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineRunCreation;
import com.lightningpom.pipeline.core.pipeline.PipelineRunPage;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRetryRequest;
import com.lightningpom.platform.infra.jdbc.DatabaseVendor;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * The run half of the pipeline store: creation and reads, the lease and queue state machine, cancellation and
 * timeout requests, and the retry-request log a retried stage reads back.
 *
 * <p>Split out of {@link JdbcPipelineStore}; every statement is verbatim from there. The shared
 * {@code RUN_COLUMNS} list lives with {@link JdbcPipelineRows}, which the chain store composes its join
 * projection from as well. The statement-executing method bodies live in {@link PipelineRunStoreSupport};
 * the SQL constants stay declared here so the tenant-scope inventory keeps reading them from this class.
 */
final class JdbcPipelineRunStore {

    /** Keeps one stage aggregate coherent while a run-level transition has already written its own row. */
    interface Mirror {
        void mirrorAttempt(UUID tenantId, UUID stageRunId, Instant at);
    }

    private final PipelineRunStoreQueries queries;
    private final PipelineRunStoreSupport support;

    JdbcPipelineRunStore(JdbcTemplate jdbc, DatabaseVendor vendor, Mirror mirror) {
        this.queries = new PipelineRunStoreQueries(jdbc, vendor);
        this.support = new PipelineRunStoreSupport(jdbc, vendor, mirror, queries);
    }

    static final String INSERT_RUN = "INSERT INTO pipeline_run (" + JdbcPipelineRows.RUN_COLUMNS + ")" + " VALUES ("
            + JdbcPipelineSql.placeholders(JdbcPipelineRows.RUN_COLUMNS.split(",").length) + ")";
    static final String SELECT_QUEUED_RUNS =
            "SELECT " + JdbcPipelineRows.RUN_COLUMNS + " FROM pipeline_run WHERE definition_format_version = 2"
                    + " AND status = 'QUEUED' AND queue_state IN ('WAITING','ADMITTED','EXPIRED')"
                    + " ORDER BY priority, queued_at_epoch_millis, created_at_epoch_millis, id LIMIT ?";
    static final String SELECT_ACTIVE_RUNS = "SELECT " + JdbcPipelineRows.RUN_COLUMNS
            + " FROM pipeline_run WHERE status IN ('QUEUED', 'RUNNING', 'PAUSED', 'CANCELLING')"
            + " AND (created_at_epoch_millis > ? OR (created_at_epoch_millis = ? AND id > ?))"
            + " ORDER BY created_at_epoch_millis, id LIMIT ?";
    static final String COUNT_ACTIVE_RUNS_TENANT = "SELECT COUNT(*) FROM pipeline_run WHERE tenant_id = ?"
            + " AND status IN ('RUNNING','PAUSED','CANCELLING')";
    static final String COUNT_ACTIVE_RUNS_BY_KEY =
            "SELECT COUNT(*) FROM pipeline_run WHERE tenant_id = ? AND concurrency_key = ?"
                    + " AND status IN ('RUNNING','PAUSED','CANCELLING')";
    static final String COUNT_ACTIVE_RUNS_BY_DEFINITION =
            "SELECT COUNT(*) FROM pipeline_run WHERE tenant_id = ? AND definition_id = ?"
                    + " AND status IN ('RUNNING','PAUSED','CANCELLING')";
    static final String COUNT_ACTIVE_RUNS_ALL =
            "SELECT COUNT(*) FROM pipeline_run WHERE status IN ('RUNNING','PAUSED','CANCELLING')";
    static final String COUNT_ACTIVE_STAGES_TENANT =
            "SELECT COUNT(*) FROM pipeline_stage_run WHERE tenant_id = ? AND status = 'RUNNING'";
    static final String COUNT_ACTIVE_STAGES_BY_DEFINITION =
            "SELECT COUNT(*) FROM pipeline_stage_run s JOIN pipeline_run r"
                    + " ON r.tenant_id = s.tenant_id AND r.id = s.run_id"
                    + " WHERE s.tenant_id = ? AND r.definition_id = ? AND s.status = 'RUNNING'";
    static final String COUNT_ACTIVE_STAGES_ALL = "SELECT COUNT(*) FROM pipeline_stage_run WHERE status = 'RUNNING'";
    static final String START_RUN = "UPDATE pipeline_run SET status = 'RUNNING', started_at_epoch_millis = ?,"
            + " active_slot = ?,"
            + " queue_state = CASE WHEN definition_format_version = 2 THEN 'ADMITTED' ELSE queue_state END,"
            + " lease_owner_instance_id = ?, lease_expires_at_epoch_millis = ?, heartbeat_at_epoch_millis = ?,"
            + " fencing_token = fencing_token + 1, updated_at_epoch_millis = ?"
            + " WHERE tenant_id = ? AND id = ? AND status = 'QUEUED' AND fencing_token = ?"
            + " AND (definition_format_version = 1 OR queue_state IN ('WAITING','ADMITTED'))";
    static final String PAUSE_RUN = "UPDATE pipeline_run SET status = 'PAUSED', lease_expires_at_epoch_millis = NULL,"
            + " heartbeat_at_epoch_millis = NULL, updated_at_epoch_millis = ?"
            + " WHERE tenant_id = ? AND id = ? AND status = 'RUNNING' AND fencing_token = ?";
    static final String RESUME_RUN = "UPDATE pipeline_run SET status = 'RUNNING',"
            + " lease_expires_at_epoch_millis = ?, heartbeat_at_epoch_millis = ?, updated_at_epoch_millis = ?"
            + " WHERE tenant_id = ? AND id = ? AND status = 'PAUSED' AND fencing_token = ?";
    static final String PAUSE_RUN_FOR_APPROVAL =
            "UPDATE pipeline_run SET status = 'PAUSED', lease_expires_at_epoch_millis = ?,"
                    + " updated_at_epoch_millis = ? WHERE tenant_id = ? AND id = ? AND status = 'RUNNING'"
                    + " AND fencing_token = ?";
    static final String WAIT_STAGE_APPROVAL_PIPELINE = "UPDATE pipeline_stage_run SET status = 'WAITING_APPROVAL',"
            + " timeout_deadline_at_epoch_millis = ?, updated_at_epoch_millis = ?"
            + " WHERE tenant_id = ? AND run_id = ? AND id = ? AND status = 'RUNNING'"
            + " AND EXISTS (SELECT 1 FROM pipeline_run r WHERE r.tenant_id = pipeline_stage_run.tenant_id"
            + " AND r.id = pipeline_stage_run.run_id AND r.status = 'RUNNING' AND r.fencing_token = ?)";
    static final String RENEW_RUN_LEASE =
            "UPDATE pipeline_run SET lease_expires_at_epoch_millis = ?, heartbeat_at_epoch_millis = ?,"
                    + " updated_at_epoch_millis = ? WHERE tenant_id = ? AND id = ?"
                    + " AND status IN ('QUEUED', 'RUNNING', 'PAUSED', 'CANCELLING') AND fencing_token = ?"
                    + " AND lease_owner_instance_id = ?";
    static final String REOPEN_RUN_FOR_STAGE_RETRY = "UPDATE pipeline_run SET status = 'QUEUED',"
            + " active_slot = NULL, queue_state = 'WAITING', queued_at_epoch_millis = ?, queue_expires_at_epoch_millis = NULL,"
            + " outputs_json = '{}', ended_at_epoch_millis = NULL, error_code = NULL, error_message = NULL,"
            + " cancel_requested_at_epoch_millis = NULL, cancel_deadline_at_epoch_millis = NULL,"
            + " lease_owner_instance_id = NULL, lease_expires_at_epoch_millis = NULL, heartbeat_at_epoch_millis = NULL,"
            + " fencing_token = fencing_token + 1, updated_at_epoch_millis = ?"
            + " WHERE tenant_id = ? AND id = ? AND status = ? AND ended_at_epoch_millis IS NOT NULL";
    static final String TAKE_OVER_RUN_LEASE =
            "UPDATE pipeline_run SET lease_owner_instance_id = ?, lease_expires_at_epoch_millis = ?,"
                    + " heartbeat_at_epoch_millis = ?, fencing_token = fencing_token + 1,"
                    + " updated_at_epoch_millis = ? WHERE tenant_id = ? AND id = ?"
                    + " AND status IN ('QUEUED', 'RUNNING', 'PAUSED', 'CANCELLING') AND fencing_token = ?";
    static final String FINISH_RUN =
            "UPDATE pipeline_run SET status = ?, error_code = ?, error_message = ?, ended_at_epoch_millis = ?,"
                    + " active_slot = NULL, lease_owner_instance_id = NULL, lease_expires_at_epoch_millis = NULL,"
                    + " heartbeat_at_epoch_millis = NULL, updated_at_epoch_millis = ?"
                    + " WHERE tenant_id = ? AND id = ? AND status IN (%s)"
                    + " AND fencing_token = ?";
    static final String REQUEST_RUN_CANCEL =
            "UPDATE pipeline_run SET cancel_requested_at_epoch_millis = ?, cancel_deadline_at_epoch_millis = ?,"
                    + " status = CASE WHEN definition_format_version = 2 THEN 'CANCELLING' ELSE status END,"
                    + " updated_at_epoch_millis = ? WHERE tenant_id = ? AND id = ?"
                    + " AND status IN ('QUEUED', 'RUNNING', 'PAUSED') AND cancel_requested_at_epoch_millis IS NULL";
    static final String REQUEST_RUN_TIMEOUT =
            "UPDATE pipeline_run SET cancel_requested_at_epoch_millis = ?, cancel_deadline_at_epoch_millis = ?,"
                    + " status = 'CANCELLING', error_code = 'RUN_TIMEOUT',"
                    + " error_message = 'pipeline run deadline elapsed', updated_at_epoch_millis = ?"
                    + " WHERE tenant_id = ? AND id = ? AND definition_format_version = 2"
                    + " AND status IN ('QUEUED','RUNNING','PAUSED') AND cancel_requested_at_epoch_millis IS NULL";
    static final String SELECT_STAGE_RETRY_REQUEST =
            "SELECT tenant_id, id, run_id, stage_run_id, instance_key, target_key, idempotency_key,"
                    + " request_sha256, result_attempt, created_at_epoch_millis"
                    + " FROM pipeline_stage_retry_request WHERE tenant_id = ? AND run_id = ? AND idempotency_key = ?";
    static final String INSERT_STAGE_RETRY_REQUEST = "INSERT INTO pipeline_stage_retry_request"
            + " (tenant_id, id, run_id, stage_run_id, instance_key, target_key, idempotency_key, request_sha256,"
            + " result_attempt, created_at_epoch_millis) SELECT ?, ?, ?, ?, ?, ?, ?, ?, ?, ?"
            + " WHERE NOT EXISTS (SELECT 1 FROM pipeline_stage_retry_request"
            + " WHERE tenant_id = ? AND run_id = ? AND idempotency_key = ?)";
    static final String INCREMENT_RUN_NO =
            "UPDATE pipeline_definition SET next_run_no = ? WHERE tenant_id = ? AND id = ?"
                    + " AND deleted_at_epoch_millis IS NULL AND enabled = ?";
    static final String INCREMENT_RERUN_RUN_NO =
            "UPDATE pipeline_definition SET next_run_no = ? WHERE tenant_id = ? AND id = ? AND enabled = ?";
    static final String SELECT_RUN_GLOBAL =
            "SELECT " + JdbcPipelineRows.RUN_COLUMNS + " FROM pipeline_run WHERE id = ?";
    static final String SELECT_RUN_SLOT_INPUT =
            "SELECT definition_format_version, concurrency_key FROM pipeline_run WHERE tenant_id = ? AND id = ?";
    static final String SELECT_RUN_BY_ID_WITH_STAGES =
            "SELECT " + JdbcPipelineRows.RUN_COLUMNS + " FROM pipeline_run r WHERE r.tenant_id = ? AND EXISTS ("
                    + " SELECT 1 FROM pipeline_stage_run s WHERE s.tenant_id = r.tenant_id AND s.run_id = r.id"
                    + " AND s.status IN ('RUNNING', 'ABNORMAL', 'FAILED') AND s.cancel_requested_at_epoch_millis IS NOT NULL"
                    + " AND (s.status != 'FAILED' OR s.error_code = 'TIMEOUT')"
                    + " AND s.cancel_ack_at_epoch_millis IS NULL"
                    + " AND (s.runner_id = ? OR s.target_id = ?))";
    static final String SELECT_RUNS_WITH_STAGES =
            "SELECT " + JdbcPipelineRows.RUN_COLUMNS + " FROM pipeline_run r WHERE EXISTS ("
                    + " SELECT 1 FROM pipeline_stage_run s WHERE s.tenant_id = r.tenant_id AND s.run_id = r.id"
                    + " AND s.status IN ('RUNNING', 'ABNORMAL', 'FAILED') AND s.cancel_requested_at_epoch_millis IS NOT NULL"
                    + " AND (s.status != 'FAILED' OR s.error_code = 'TIMEOUT')"
                    + " AND s.cancel_ack_at_epoch_millis IS NULL)";

    public Optional<PipelineRun> findRun(UUID tenantId, UUID runId) {
        return queries.findRun(tenantId, runId);
    }

    public Optional<PipelineRun> findRunByIdempotency(UUID tenantId, UUID definitionId, String idempotencyKey) {
        return queries.findRunByIdempotency(tenantId, definitionId, idempotencyKey);
    }

    public Optional<PipelineRun> activeRun(UUID tenantId, UUID definitionId) {
        return queries.activeRun(tenantId, definitionId);
    }

    public PipelineRunCreation createRun(PipelineDefinition definition, PipelineRun requested) {
        return support.createRun(definition, requested);
    }

    public PipelineRunPage runHistory(UUID tenantId, UUID definitionId, Long beforeRunNo, int limit) {
        return queries.runHistory(tenantId, definitionId, beforeRunNo, limit);
    }

    public PageResult<PipelineRun> runPage(
            UUID tenantId, UUID definitionId, PipelineRunStatus status, Instant from, Instant to, PageRequest page) {
        return queries.runPage(tenantId, definitionId, status, from, to, page);
    }

    public Optional<PipelineRun> findRunGlobally(UUID runId) {
        return queries.findRunGlobally(runId);
    }

    public List<PipelineRun> queuedRuns(Instant now, int limit) {
        return queries.queuedRuns(now, limit);
    }

    public List<PipelineRun> activeRuns(long afterCreatedAtEpochMillis, UUID afterId, int limit) {
        return queries.activeRuns(afterCreatedAtEpochMillis, afterId, limit);
    }

    public int countActiveRuns(UUID tenantId) {
        return queries.countActiveRuns(tenantId);
    }

    public int countActiveRunsByKey(UUID tenantId, String concurrencyKey) {
        return queries.countActiveRunsByKey(tenantId, concurrencyKey);
    }

    public int countActiveRunsByDefinition(UUID tenantId, UUID definitionId) {
        return queries.countActiveRunsByDefinition(tenantId, definitionId);
    }

    public int countAllActiveRuns() {
        return queries.countAllActiveRuns();
    }

    public int countActiveStages(UUID tenantId) {
        return queries.countActiveStages(tenantId);
    }

    public int countActiveStagesByDefinition(UUID tenantId, UUID definitionId) {
        return queries.countActiveStagesByDefinition(tenantId, definitionId);
    }

    public int countAllActiveStages() {
        return queries.countAllActiveStages();
    }

    public boolean claimRun(
            UUID tenantId, UUID runId, long expectedToken, String owner, Instant leaseExpiresAt, Instant now) {
        return support.claimRun(tenantId, runId, expectedToken, owner, leaseExpiresAt, now);
    }

    public boolean pauseRun(UUID tenantId, UUID runId, long token, Instant now) {
        return support.pauseRun(tenantId, runId, token, now);
    }

    public boolean resumeRun(UUID tenantId, UUID runId, long token, Instant leaseExpiresAt, Instant now) {
        return support.resumeRun(tenantId, runId, token, leaseExpiresAt, now);
    }

    public boolean pauseForApproval(
            UUID tenantId,
            UUID runId,
            UUID stageRunId,
            long token,
            Instant approvalDeadline,
            Instant leaseExpiresAt,
            Instant now) {
        return support.pauseForApproval(tenantId, runId, stageRunId, token, approvalDeadline, leaseExpiresAt, now);
    }

    public boolean heartbeatRun(
            UUID tenantId, UUID runId, long token, String owner, Instant leaseExpiresAt, Instant now) {
        return support.heartbeatRun(tenantId, runId, token, owner, leaseExpiresAt, now);
    }

    public boolean reopenRunForStageRetry(
            UUID tenantId,
            UUID runId,
            PipelineRunStatus expectedStatus,
            String owner,
            Instant leaseExpiresAt,
            Instant now) {
        return support.reopenRunForStageRetry(tenantId, runId, expectedStatus, owner, leaseExpiresAt, now);
    }

    public Optional<PipelineStageRetryRequest> findStageRetryRequest(UUID tenantId, UUID runId, String idempotencyKey) {
        return queries.findStageRetryRequest(tenantId, runId, idempotencyKey);
    }

    public boolean createStageRetryRequest(PipelineStageRetryRequest request) {
        return support.createStageRetryRequest(request);
    }

    public boolean recoverRun(
            UUID tenantId, UUID runId, long expectedToken, String owner, Instant leaseExpiresAt, Instant now) {
        return support.recoverRun(tenantId, runId, expectedToken, owner, leaseExpiresAt, now);
    }

    public boolean finishRun(
            UUID tenantId,
            UUID runId,
            long token,
            PipelineRunStatus status,
            String errorCode,
            String errorMessage,
            Instant endedAt) {
        return support.finishRun(tenantId, runId, token, status, errorCode, errorMessage, endedAt);
    }

    public boolean requestRunCancel(UUID tenantId, UUID runId, Instant deadline, Instant requestedAt) {
        return support.requestRunCancel(tenantId, runId, deadline, requestedAt);
    }

    public boolean requestRunTimeout(UUID tenantId, UUID runId, Instant deadline, Instant requestedAt) {
        return support.requestRunTimeout(tenantId, runId, deadline, requestedAt);
    }

    public List<PipelineRun> runsAwaitingCancelAck() {
        return queries.runsAwaitingCancelAck();
    }

    public List<PipelineRun> runsAwaitingCancelAckForAgent(UUID tenantId, UUID agentId) {
        return queries.runsAwaitingCancelAckForAgent(tenantId, agentId);
    }
}
