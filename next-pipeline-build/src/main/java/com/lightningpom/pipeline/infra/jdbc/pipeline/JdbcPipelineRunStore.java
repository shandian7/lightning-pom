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
import com.lightningpom.core.pipeline.PipelineConflictException;
import com.lightningpom.core.pipeline.PipelineNotFoundException;
import com.lightningpom.core.pipeline.PipelineRunStatus;
import com.lightningpom.core.pipeline.PipelineTriggerSource;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinition;
import com.lightningpom.pipeline.core.pipeline.PipelineDisabledException;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineRunCreation;
import com.lightningpom.pipeline.core.pipeline.PipelineRunPage;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRetryRequest;
import com.lightningpom.pipeline.core.pipeline.PipelineState;
import com.lightningpom.platform.infra.jdbc.ConstraintViolations;
import com.lightningpom.platform.infra.jdbc.DatabaseVendor;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.IntStream;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

/**
 * The run half of the pipeline store: creation and reads, the lease and queue state machine, cancellation and
 * timeout requests, and the retry-request log a retried stage reads back.
 *
 * <p>Split out of {@link JdbcPipelineStore}; every statement is verbatim from there. The shared
 * {@code RUN_COLUMNS} list lives with {@link JdbcPipelineRows}, which the chain store composes its join
 * projection from as well.
 */
final class JdbcPipelineRunStore {

    /** Keeps one stage aggregate coherent while a run-level transition has already written its own row. */
    interface Mirror {
        void mirrorAttempt(UUID tenantId, UUID stageRunId, Instant at);
    }

    private final JdbcTemplate jdbc;
    private final DatabaseVendor vendor;
    private final Mirror mirror;

    JdbcPipelineRunStore(JdbcTemplate jdbc, DatabaseVendor vendor, Mirror mirror) {
        this.jdbc = jdbc;
        this.vendor = vendor;
        this.mirror = mirror;
    }

    private static final int MAX_ACTIVE_SLOTS = 100;
    private static final String INSERT_RUN = "INSERT INTO pipeline_run (" + JdbcPipelineRows.RUN_COLUMNS + ")"
            + " VALUES (" + JdbcPipelineSql.placeholders(JdbcPipelineRows.RUN_COLUMNS.split(",").length) + ")";
    private static final String SELECT_QUEUED_RUNS =
            "SELECT " + JdbcPipelineRows.RUN_COLUMNS + " FROM pipeline_run WHERE definition_format_version = 2"
                    + " AND status = 'QUEUED' AND queue_state IN ('WAITING','ADMITTED','EXPIRED')"
                    + " ORDER BY priority, queued_at_epoch_millis, created_at_epoch_millis, id LIMIT ?";
    private static final String SELECT_ACTIVE_RUNS = "SELECT " + JdbcPipelineRows.RUN_COLUMNS
            + " FROM pipeline_run WHERE status IN ('QUEUED', 'RUNNING', 'PAUSED', 'CANCELLING')"
            + " AND (created_at_epoch_millis > ? OR (created_at_epoch_millis = ? AND id > ?))"
            + " ORDER BY created_at_epoch_millis, id LIMIT ?";
    private static final String COUNT_ACTIVE_RUNS_TENANT = "SELECT COUNT(*) FROM pipeline_run WHERE tenant_id = ?"
            + " AND status IN ('RUNNING','PAUSED','CANCELLING')";
    private static final String COUNT_ACTIVE_RUNS_BY_KEY =
            "SELECT COUNT(*) FROM pipeline_run WHERE tenant_id = ? AND concurrency_key = ?"
                    + " AND status IN ('RUNNING','PAUSED','CANCELLING')";
    private static final String COUNT_ACTIVE_RUNS_BY_DEFINITION =
            "SELECT COUNT(*) FROM pipeline_run WHERE tenant_id = ? AND definition_id = ?"
                    + " AND status IN ('RUNNING','PAUSED','CANCELLING')";
    private static final String COUNT_ACTIVE_RUNS_ALL =
            "SELECT COUNT(*) FROM pipeline_run WHERE status IN ('RUNNING','PAUSED','CANCELLING')";
    private static final String COUNT_ACTIVE_STAGES_TENANT =
            "SELECT COUNT(*) FROM pipeline_stage_run WHERE tenant_id = ? AND status = 'RUNNING'";
    private static final String COUNT_ACTIVE_STAGES_BY_DEFINITION =
            "SELECT COUNT(*) FROM pipeline_stage_run s JOIN pipeline_run r"
                    + " ON r.tenant_id = s.tenant_id AND r.id = s.run_id"
                    + " WHERE s.tenant_id = ? AND r.definition_id = ? AND s.status = 'RUNNING'";
    private static final String COUNT_ACTIVE_STAGES_ALL =
            "SELECT COUNT(*) FROM pipeline_stage_run WHERE status = 'RUNNING'";
    private static final String START_RUN = "UPDATE pipeline_run SET status = 'RUNNING', started_at_epoch_millis = ?,"
            + " active_slot = ?,"
            + " queue_state = CASE WHEN definition_format_version = 2 THEN 'ADMITTED' ELSE queue_state END,"
            + " lease_owner_instance_id = ?, lease_expires_at_epoch_millis = ?, heartbeat_at_epoch_millis = ?,"
            + " fencing_token = fencing_token + 1, updated_at_epoch_millis = ?"
            + " WHERE tenant_id = ? AND id = ? AND status = 'QUEUED' AND fencing_token = ?"
            + " AND (definition_format_version = 1 OR queue_state IN ('WAITING','ADMITTED'))";
    private static final String PAUSE_RUN =
            "UPDATE pipeline_run SET status = 'PAUSED', lease_expires_at_epoch_millis = NULL,"
                    + " heartbeat_at_epoch_millis = NULL, updated_at_epoch_millis = ?"
                    + " WHERE tenant_id = ? AND id = ? AND status = 'RUNNING' AND fencing_token = ?";
    private static final String RESUME_RUN = "UPDATE pipeline_run SET status = 'RUNNING',"
            + " lease_expires_at_epoch_millis = ?, heartbeat_at_epoch_millis = ?, updated_at_epoch_millis = ?"
            + " WHERE tenant_id = ? AND id = ? AND status = 'PAUSED' AND fencing_token = ?";
    private static final String PAUSE_RUN_FOR_APPROVAL =
            "UPDATE pipeline_run SET status = 'PAUSED', lease_expires_at_epoch_millis = ?,"
                    + " updated_at_epoch_millis = ? WHERE tenant_id = ? AND id = ? AND status = 'RUNNING'"
                    + " AND fencing_token = ?";
    private static final String WAIT_STAGE_APPROVAL_PIPELINE =
            "UPDATE pipeline_stage_run SET status = 'WAITING_APPROVAL',"
                    + " timeout_deadline_at_epoch_millis = ?, updated_at_epoch_millis = ?"
                    + " WHERE tenant_id = ? AND run_id = ? AND id = ? AND status = 'RUNNING'"
                    + " AND EXISTS (SELECT 1 FROM pipeline_run r WHERE r.tenant_id = pipeline_stage_run.tenant_id"
                    + " AND r.id = pipeline_stage_run.run_id AND r.status = 'RUNNING' AND r.fencing_token = ?)";
    private static final String RENEW_RUN_LEASE =
            "UPDATE pipeline_run SET lease_expires_at_epoch_millis = ?, heartbeat_at_epoch_millis = ?,"
                    + " updated_at_epoch_millis = ? WHERE tenant_id = ? AND id = ?"
                    + " AND status IN ('QUEUED', 'RUNNING', 'PAUSED', 'CANCELLING') AND fencing_token = ?"
                    + " AND lease_owner_instance_id = ?";
    private static final String REOPEN_RUN_FOR_STAGE_RETRY = "UPDATE pipeline_run SET status = 'QUEUED',"
            + " active_slot = NULL, queue_state = 'WAITING', queued_at_epoch_millis = ?, queue_expires_at_epoch_millis = NULL,"
            + " outputs_json = '{}', ended_at_epoch_millis = NULL, error_code = NULL, error_message = NULL,"
            + " cancel_requested_at_epoch_millis = NULL, cancel_deadline_at_epoch_millis = NULL,"
            + " lease_owner_instance_id = NULL, lease_expires_at_epoch_millis = NULL, heartbeat_at_epoch_millis = NULL,"
            + " fencing_token = fencing_token + 1, updated_at_epoch_millis = ?"
            + " WHERE tenant_id = ? AND id = ? AND status = ? AND ended_at_epoch_millis IS NOT NULL";
    private static final String TAKE_OVER_RUN_LEASE =
            "UPDATE pipeline_run SET lease_owner_instance_id = ?, lease_expires_at_epoch_millis = ?,"
                    + " heartbeat_at_epoch_millis = ?, fencing_token = fencing_token + 1,"
                    + " updated_at_epoch_millis = ? WHERE tenant_id = ? AND id = ?"
                    + " AND status IN ('QUEUED', 'RUNNING', 'PAUSED', 'CANCELLING') AND fencing_token = ?";
    private static final String FINISH_RUN =
            "UPDATE pipeline_run SET status = ?, error_code = ?, error_message = ?, ended_at_epoch_millis = ?,"
                    + " active_slot = NULL, lease_owner_instance_id = NULL, lease_expires_at_epoch_millis = NULL,"
                    + " heartbeat_at_epoch_millis = NULL, updated_at_epoch_millis = ?"
                    + " WHERE tenant_id = ? AND id = ? AND status IN (%s)"
                    + " AND fencing_token = ?";
    private static final String REQUEST_RUN_CANCEL =
            "UPDATE pipeline_run SET cancel_requested_at_epoch_millis = ?, cancel_deadline_at_epoch_millis = ?,"
                    + " status = CASE WHEN definition_format_version = 2 THEN 'CANCELLING' ELSE status END,"
                    + " updated_at_epoch_millis = ? WHERE tenant_id = ? AND id = ?"
                    + " AND status IN ('QUEUED', 'RUNNING', 'PAUSED') AND cancel_requested_at_epoch_millis IS NULL";
    private static final String REQUEST_RUN_TIMEOUT =
            "UPDATE pipeline_run SET cancel_requested_at_epoch_millis = ?, cancel_deadline_at_epoch_millis = ?,"
                    + " status = 'CANCELLING', error_code = 'RUN_TIMEOUT',"
                    + " error_message = 'pipeline run deadline elapsed', updated_at_epoch_millis = ?"
                    + " WHERE tenant_id = ? AND id = ? AND definition_format_version = 2"
                    + " AND status IN ('QUEUED','RUNNING','PAUSED') AND cancel_requested_at_epoch_millis IS NULL";
    private static final String SELECT_STAGE_RETRY_REQUEST =
            "SELECT tenant_id, id, run_id, stage_run_id, instance_key, target_key, idempotency_key,"
                    + " request_sha256, result_attempt, created_at_epoch_millis"
                    + " FROM pipeline_stage_retry_request WHERE tenant_id = ? AND run_id = ? AND idempotency_key = ?";
    private static final String INSERT_STAGE_RETRY_REQUEST = "INSERT INTO pipeline_stage_retry_request"
            + " (tenant_id, id, run_id, stage_run_id, instance_key, target_key, idempotency_key, request_sha256,"
            + " result_attempt, created_at_epoch_millis) SELECT ?, ?, ?, ?, ?, ?, ?, ?, ?, ?"
            + " WHERE NOT EXISTS (SELECT 1 FROM pipeline_stage_retry_request"
            + " WHERE tenant_id = ? AND run_id = ? AND idempotency_key = ?)";
    private static final String INCREMENT_RUN_NO =
            "UPDATE pipeline_definition SET next_run_no = ? WHERE tenant_id = ? AND id = ?"
                    + " AND deleted_at_epoch_millis IS NULL AND enabled = ?";
    private static final String INCREMENT_RERUN_RUN_NO =
            "UPDATE pipeline_definition SET next_run_no = ? WHERE tenant_id = ? AND id = ? AND enabled = ?";
    private static final String SELECT_RUN_GLOBAL =
            "SELECT " + JdbcPipelineRows.RUN_COLUMNS + " FROM pipeline_run WHERE id = ?";
    private static final String SELECT_RUN_SLOT_INPUT =
            "SELECT definition_format_version, concurrency_key FROM pipeline_run WHERE tenant_id = ? AND id = ?";
    private static final String SELECT_RUN_BY_ID_WITH_STAGES =
            "SELECT " + JdbcPipelineRows.RUN_COLUMNS + " FROM pipeline_run r WHERE r.tenant_id = ? AND EXISTS ("
                    + " SELECT 1 FROM pipeline_stage_run s WHERE s.tenant_id = r.tenant_id AND s.run_id = r.id"
                    + " AND s.status IN ('RUNNING', 'ABNORMAL', 'FAILED') AND s.cancel_requested_at_epoch_millis IS NOT NULL"
                    + " AND (s.status != 'FAILED' OR s.error_code = 'TIMEOUT')"
                    + " AND s.cancel_ack_at_epoch_millis IS NULL"
                    + " AND (s.runner_id = ? OR s.target_id = ?))";
    private static final String SELECT_RUNS_WITH_STAGES =
            "SELECT " + JdbcPipelineRows.RUN_COLUMNS + " FROM pipeline_run r WHERE EXISTS ("
                    + " SELECT 1 FROM pipeline_stage_run s WHERE s.tenant_id = r.tenant_id AND s.run_id = r.id"
                    + " AND s.status IN ('RUNNING', 'ABNORMAL', 'FAILED') AND s.cancel_requested_at_epoch_millis IS NOT NULL"
                    + " AND (s.status != 'FAILED' OR s.error_code = 'TIMEOUT')"
                    + " AND s.cancel_ack_at_epoch_millis IS NULL)";

    private record RunSlotInput(int formatVersion, String concurrencyKey) {}

    private static final RowMapper<PipelineRun> RUN_MAPPER = JdbcPipelineRows::mapRun;

    private static final RowMapper<PipelineStageRetryRequest> STAGE_RETRY_REQUEST_MAPPER =
            (row, index) -> new PipelineStageRetryRequest(
                    UUID.fromString(row.getString("id")),
                    UUID.fromString(row.getString("tenant_id")),
                    UUID.fromString(row.getString("run_id")),
                    UUID.fromString(row.getString("stage_run_id")),
                    row.getString("instance_key"),
                    row.getString("target_key"),
                    row.getString("idempotency_key"),
                    row.getString("request_sha256"),
                    row.getObject("result_attempt", Integer.class),
                    Instant.ofEpochMilli(row.getLong("created_at_epoch_millis")));

    public Optional<PipelineRun> findRun(UUID tenantId, UUID runId) {
        return jdbc
                .query(
                        "SELECT " + JdbcPipelineRows.RUN_COLUMNS + " FROM pipeline_run WHERE tenant_id = ? AND id = ?",
                        RUN_MAPPER,
                        tenantId.toString(),
                        runId.toString())
                .stream()
                .findFirst();
    }

    public Optional<PipelineRun> findRunByIdempotency(UUID tenantId, UUID definitionId, String idempotencyKey) {
        return jdbc
                .query(
                        "SELECT " + JdbcPipelineRows.RUN_COLUMNS
                                + " FROM pipeline_run WHERE tenant_id = ? AND definition_id = ?"
                                + " AND idempotency_key = ?",
                        RUN_MAPPER,
                        tenantId.toString(),
                        definitionId.toString(),
                        idempotencyKey)
                .stream()
                .findFirst();
    }

    public Optional<PipelineRun> activeRun(UUID tenantId, UUID definitionId) {
        return jdbc
                .query(
                        "SELECT " + JdbcPipelineRows.RUN_COLUMNS
                                + " FROM pipeline_run WHERE tenant_id = ? AND definition_id = ?"
                                + " AND status IN ('QUEUED', 'RUNNING', 'PAUSED', 'CANCELLING') ORDER BY created_at_epoch_millis LIMIT 1",
                        RUN_MAPPER,
                        tenantId.toString(),
                        definitionId.toString())
                .stream()
                .findFirst();
    }

    public PipelineRunCreation createRun(PipelineDefinition definition, PipelineRun requested) {
        String lock = "SELECT next_run_no, enabled, deleted_at_epoch_millis FROM pipeline_definition"
                + " WHERE tenant_id = ? AND id = ?" + (vendor == DatabaseVendor.SQLITE ? "" : " FOR UPDATE");
        List<Map<String, Object>> rows = jdbc.queryForList(
                lock, definition.tenantId().toString(), definition.id().toString());
        if (rows.isEmpty()) {
            throw new PipelineNotFoundException("pipeline definition not found");
        }
        Map<String, Object> row = rows.getFirst();
        if (row.get("deleted_at_epoch_millis") != null && requested.triggerSource() != PipelineTriggerSource.RERUN) {
            throw new PipelineNotFoundException("pipeline definition not found");
        }
        Object enabled = row.get("enabled");
        boolean isEnabled =
                enabled instanceof Boolean value ? value : enabled instanceof Number number && number.intValue() != 0;
        if (!isEnabled) {
            throw new PipelineDisabledException("pipeline is disabled");
        }
        if (requested.idempotencyKey() != null) {
            PipelineRun existing = findRunByIdempotency(
                            definition.tenantId(), definition.id(), requested.idempotencyKey())
                    .orElse(null);
            if (existing != null) {
                return new PipelineRunCreation(existing, true);
            }
        }
        long runNo = ((Number) row.get("next_run_no")).longValue();
        boolean rerunDeleted = requested.triggerSource() == PipelineTriggerSource.RERUN;
        int changed = jdbc.update(
                rerunDeleted ? INCREMENT_RERUN_RUN_NO : INCREMENT_RUN_NO,
                runNo + 1,
                definition.tenantId().toString(),
                definition.id().toString(),
                // SQLite has no BOOLEAN type and stores 0/1; MySQL and PostgreSQL both take a real boolean.
                vendor == DatabaseVendor.SQLITE ? 1 : true);
        if (changed != 1) {
            throw new PipelineConflictException("pipeline definition changed while creating the run", null);
        }
        PipelineRun allocated = requested.withRunNo(runNo);
        try {
            insertRun(allocated);
        } catch (DataAccessException conflict) {
            if (ConstraintViolations.isUniqueViolation(conflict)) {
                if (requested.idempotencyKey() != null) {
                    PipelineRun existing = findRunByIdempotency(
                                    definition.tenantId(), definition.id(), requested.idempotencyKey())
                            .orElse(null);
                    if (existing != null) {
                        return new PipelineRunCreation(existing, true);
                    }
                }
                PipelineRun active =
                        activeRun(definition.tenantId(), definition.id()).orElse(null);
                throw new PipelineConflictException(
                        "another pipeline run is already active", active == null ? null : active.id());
            }
            throw conflict;
        }
        return new PipelineRunCreation(allocated, false);
    }

    public PipelineRunPage runHistory(UUID tenantId, UUID definitionId, Long beforeRunNo, int limit) {
        List<Object> args = new ArrayList<>();
        args.add(tenantId.toString());
        args.add(definitionId.toString());
        String predicate = " FROM pipeline_run WHERE tenant_id = ? AND definition_id = ?";
        if (beforeRunNo != null) {
            predicate += " AND run_no < ?";
            args.add(beforeRunNo);
        }
        predicate += " ORDER BY run_no DESC LIMIT ?";
        args.add(limit);
        String sql = "SELECT " + JdbcPipelineRows.RUN_COLUMNS + predicate;
        List<PipelineRun> rows = jdbc.query(sql, RUN_MAPPER, args.toArray());
        long next = rows.isEmpty()
                ? (beforeRunNo == null ? 0 : beforeRunNo)
                : rows.getLast().runNo();
        return new PipelineRunPage(rows, next);
    }

    public PageResult<PipelineRun> runPage(
            UUID tenantId, UUID definitionId, PipelineRunStatus status, Instant from, Instant to, PageRequest page) {
        List<Object> args = new ArrayList<>();
        StringBuilder predicate = new StringBuilder(" FROM pipeline_run WHERE tenant_id = ?");
        args.add(tenantId.toString());
        if (definitionId != null) {
            predicate.append(" AND definition_id = ?");
            args.add(definitionId.toString());
        }
        if (status != null) {
            predicate.append(" AND status = ?");
            args.add(status.name());
        }
        if (from != null) {
            predicate.append(" AND created_at_epoch_millis >= ?");
            args.add(from.toEpochMilli());
        }
        if (to != null) {
            predicate.append(" AND created_at_epoch_millis <= ?");
            args.add(to.toEpochMilli());
        }
        String countSql = "SELECT COUNT(*)" + predicate;
        Integer total = jdbc.queryForObject(countSql, Integer.class, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(page.size());
        pageArgs.add(page.offset());
        String pageSql = "SELECT " + JdbcPipelineRows.RUN_COLUMNS + predicate
                + " ORDER BY created_at_epoch_millis DESC, id DESC LIMIT ? OFFSET ?";
        List<PipelineRun> rows = jdbc.query(pageSql, RUN_MAPPER, pageArgs.toArray());
        int count = total == null ? 0 : total;
        return new PageResult<>(rows, count, page.size(), page.current(), page.pages(count));
    }

    public Optional<PipelineRun> findRunGlobally(UUID runId) {
        return jdbc.query(SELECT_RUN_GLOBAL, RUN_MAPPER, runId.toString()).stream()
                .findFirst();
    }

    public List<PipelineRun> queuedRuns(Instant now, int limit) {
        return jdbc.query(SELECT_QUEUED_RUNS, RUN_MAPPER, limit);
    }

    public List<PipelineRun> activeRuns(long afterCreatedAtEpochMillis, UUID afterId, int limit) {
        return jdbc.query(
                SELECT_ACTIVE_RUNS,
                RUN_MAPPER,
                afterCreatedAtEpochMillis,
                afterCreatedAtEpochMillis,
                afterId == null ? "" : afterId.toString(),
                limit);
    }

    public int countActiveRuns(UUID tenantId) {
        Integer count = jdbc.queryForObject(
                JdbcPipelineSql.currentRead(vendor, COUNT_ACTIVE_RUNS_TENANT), Integer.class, tenantId.toString());
        return count == null ? 0 : count;
    }

    public int countActiveRunsByKey(UUID tenantId, String concurrencyKey) {
        Integer count = jdbc.queryForObject(
                JdbcPipelineSql.currentRead(vendor, COUNT_ACTIVE_RUNS_BY_KEY),
                Integer.class,
                tenantId.toString(),
                concurrencyKey);
        return count == null ? 0 : count;
    }

    public int countActiveRunsByDefinition(UUID tenantId, UUID definitionId) {
        Integer count = jdbc.queryForObject(
                JdbcPipelineSql.currentRead(vendor, COUNT_ACTIVE_RUNS_BY_DEFINITION),
                Integer.class,
                tenantId.toString(),
                definitionId.toString());
        return count == null ? 0 : count;
    }

    public int countAllActiveRuns() {
        Integer count = jdbc.queryForObject(JdbcPipelineSql.currentRead(vendor, COUNT_ACTIVE_RUNS_ALL), Integer.class);
        return count == null ? 0 : count;
    }

    public int countActiveStages(UUID tenantId) {
        Integer count = jdbc.queryForObject(
                JdbcPipelineSql.currentRead(vendor, COUNT_ACTIVE_STAGES_TENANT), Integer.class, tenantId.toString());
        return count == null ? 0 : count;
    }

    public int countActiveStagesByDefinition(UUID tenantId, UUID definitionId) {
        Integer count = jdbc.queryForObject(
                JdbcPipelineSql.currentRead(vendor, COUNT_ACTIVE_STAGES_BY_DEFINITION),
                Integer.class,
                tenantId.toString(),
                definitionId.toString());
        return count == null ? 0 : count;
    }

    public int countAllActiveStages() {
        Integer count =
                jdbc.queryForObject(JdbcPipelineSql.currentRead(vendor, COUNT_ACTIVE_STAGES_ALL), Integer.class);
        return count == null ? 0 : count;
    }

    public boolean claimRun(
            UUID tenantId, UUID runId, long expectedToken, String owner, Instant leaseExpiresAt, Instant now) {
        List<RunSlotInput> inputs = jdbc.query(
                SELECT_RUN_SLOT_INPUT,
                (row, _) -> new RunSlotInput(row.getInt("definition_format_version"), row.getString("concurrency_key")),
                tenantId.toString(),
                runId.toString());
        if (inputs.isEmpty()) {
            return false;
        }
        RunSlotInput input = inputs.getFirst();
        Integer slot = input.formatVersion() == 2 ? nextActiveSlot(tenantId, input.concurrencyKey()) : null;
        int attempts = input.formatVersion() == 2 ? MAX_ACTIVE_SLOTS : 1;
        // A busy key with every slot taken is a queue decision, not a claim: the caller keeps the run QUEUED.
        for (int attempt = 0; attempt < attempts; attempt++) {
            if (input.formatVersion() == 2 && slot == null) {
                return false;
            }
            try {
                return jdbc.update(
                                START_RUN,
                                now.toEpochMilli(),
                                slot,
                                owner,
                                leaseExpiresAt.toEpochMilli(),
                                now.toEpochMilli(),
                                now.toEpochMilli(),
                                tenantId.toString(),
                                runId.toString(),
                                expectedToken)
                        == 1;
            } catch (DataAccessException conflict) {
                if (!ConstraintViolations.isUniqueViolation(conflict)) {
                    throw conflict;
                }
                // Another instance took the slot between our read and this update; pick the next free one.
                slot = nextActiveSlot(tenantId, input.concurrencyKey());
            }
        }
        return false;
    }

    private Integer nextActiveSlot(UUID tenantId, String concurrencyKey) {
        if (concurrencyKey == null) {
            return 1;
        }
        List<Integer> occupied = jdbc.queryForList(
                "SELECT active_slot FROM pipeline_run WHERE tenant_id = ? AND concurrency_key = ?"
                        + " AND active_slot IS NOT NULL",
                Integer.class,
                tenantId.toString(),
                concurrencyKey);
        Set<Integer> taken = Set.copyOf(occupied);
        return IntStream.rangeClosed(1, MAX_ACTIVE_SLOTS)
                .filter(slot -> !taken.contains(slot))
                .boxed()
                .findFirst()
                .orElse(null);
    }

    public boolean pauseRun(UUID tenantId, UUID runId, long token, Instant now) {
        return jdbc.update(PAUSE_RUN, now.toEpochMilli(), tenantId.toString(), runId.toString(), token) == 1;
    }

    public boolean resumeRun(UUID tenantId, UUID runId, long token, Instant leaseExpiresAt, Instant now) {
        return jdbc.update(
                        RESUME_RUN,
                        leaseExpiresAt.toEpochMilli(),
                        now.toEpochMilli(),
                        now.toEpochMilli(),
                        tenantId.toString(),
                        runId.toString(),
                        token)
                == 1;
    }

    public boolean pauseForApproval(
            UUID tenantId,
            UUID runId,
            UUID stageRunId,
            long token,
            Instant approvalDeadline,
            Instant leaseExpiresAt,
            Instant now) {
        int stage = jdbc.update(
                WAIT_STAGE_APPROVAL_PIPELINE,
                approvalDeadline.toEpochMilli(),
                now.toEpochMilli(),
                tenantId.toString(),
                runId.toString(),
                stageRunId.toString(),
                token);
        if (stage != 1) {
            return false;
        }
        mirror.mirrorAttempt(tenantId, stageRunId, now);
        return jdbc.update(
                        PAUSE_RUN_FOR_APPROVAL,
                        leaseExpiresAt.toEpochMilli(),
                        now.toEpochMilli(),
                        tenantId.toString(),
                        runId.toString(),
                        token)
                == 1;
    }

    public boolean heartbeatRun(
            UUID tenantId, UUID runId, long token, String owner, Instant leaseExpiresAt, Instant now) {
        return jdbc.update(
                        RENEW_RUN_LEASE,
                        leaseExpiresAt.toEpochMilli(),
                        now.toEpochMilli(),
                        now.toEpochMilli(),
                        tenantId.toString(),
                        runId.toString(),
                        token,
                        owner)
                == 1;
    }

    public boolean reopenRunForStageRetry(
            UUID tenantId,
            UUID runId,
            PipelineRunStatus expectedStatus,
            String owner,
            Instant leaseExpiresAt,
            Instant now) {
        return jdbc.update(
                        REOPEN_RUN_FOR_STAGE_RETRY,
                        now.toEpochMilli(),
                        now.toEpochMilli(),
                        tenantId.toString(),
                        runId.toString(),
                        expectedStatus.name())
                == 1;
    }

    public Optional<PipelineStageRetryRequest> findStageRetryRequest(UUID tenantId, UUID runId, String idempotencyKey) {
        return jdbc
                .query(
                        SELECT_STAGE_RETRY_REQUEST,
                        STAGE_RETRY_REQUEST_MAPPER,
                        tenantId.toString(),
                        runId.toString(),
                        idempotencyKey)
                .stream()
                .findFirst();
    }

    public boolean createStageRetryRequest(PipelineStageRetryRequest request) {
        try {
            return jdbc.update(
                            INSERT_STAGE_RETRY_REQUEST,
                            request.tenantId().toString(),
                            request.id().toString(),
                            request.runId().toString(),
                            request.stageRunId().toString(),
                            request.instanceKey(),
                            request.targetKey(),
                            request.idempotencyKey(),
                            request.requestSha256(),
                            request.resultAttempt(),
                            request.createdAt().toEpochMilli(),
                            request.tenantId().toString(),
                            request.runId().toString(),
                            request.idempotencyKey())
                    == 1;
        } catch (DataAccessException conflict) {
            if (ConstraintViolations.isUniqueViolation(conflict)) {
                return false;
            }
            throw conflict;
        }
    }

    public boolean recoverRun(
            UUID tenantId, UUID runId, long expectedToken, String owner, Instant leaseExpiresAt, Instant now) {
        return jdbc.update(
                        TAKE_OVER_RUN_LEASE,
                        owner,
                        leaseExpiresAt.toEpochMilli(),
                        now.toEpochMilli(),
                        now.toEpochMilli(),
                        tenantId.toString(),
                        runId.toString(),
                        expectedToken)
                == 1;
    }

    public boolean finishRun(
            UUID tenantId,
            UUID runId,
            long token,
            PipelineRunStatus status,
            String errorCode,
            String errorMessage,
            Instant endedAt) {
        List<String> sources = PipelineState.runSourcesFor(status).stream()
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
        args.add(endedAt.toEpochMilli());
        args.add(endedAt.toEpochMilli());
        args.add(tenantId.toString());
        args.add(runId.toString());
        args.addAll(sources);
        args.add(token);
        return jdbc.update(FINISH_RUN.formatted(JdbcPipelineSql.placeholders(sources.size())), args.toArray()) == 1;
    }

    public boolean requestRunCancel(UUID tenantId, UUID runId, Instant deadline, Instant requestedAt) {
        return jdbc.update(
                        REQUEST_RUN_CANCEL,
                        requestedAt.toEpochMilli(),
                        deadline.toEpochMilli(),
                        requestedAt.toEpochMilli(),
                        tenantId.toString(),
                        runId.toString())
                == 1;
    }

    public boolean requestRunTimeout(UUID tenantId, UUID runId, Instant deadline, Instant requestedAt) {
        return jdbc.update(
                        REQUEST_RUN_TIMEOUT,
                        requestedAt.toEpochMilli(),
                        deadline.toEpochMilli(),
                        requestedAt.toEpochMilli(),
                        tenantId.toString(),
                        runId.toString())
                == 1;
    }

    public List<PipelineRun> runsAwaitingCancelAck() {
        return jdbc.query(SELECT_RUNS_WITH_STAGES, RUN_MAPPER);
    }

    public List<PipelineRun> runsAwaitingCancelAckForAgent(UUID tenantId, UUID agentId) {
        return jdbc.query(
                SELECT_RUN_BY_ID_WITH_STAGES, RUN_MAPPER, tenantId.toString(), agentId.toString(), agentId.toString());
    }

    private void insertRun(PipelineRun run) {
        jdbc.update(
                INSERT_RUN,
                run.tenantId().toString(),
                run.id().toString(),
                run.definitionId().toString(),
                run.definitionVersion(),
                run.definitionSnapshotJson(),
                run.runNo(),
                run.status().name(),
                run.triggerSource().name(),
                run.triggeredBy(),
                run.idempotencyKey(),
                JdbcPipelineSql.uuid(run.rerunOf()),
                JdbcPipelineSql.instant(run.cancelRequestedAt()),
                JdbcPipelineSql.instant(run.cancelDeadlineAt()),
                JdbcPipelineSql.instant(run.startedAt()),
                JdbcPipelineSql.instant(run.endedAt()),
                run.errorCode(),
                run.errorMessage(),
                run.leaseOwnerInstanceId(),
                JdbcPipelineSql.instant(run.leaseExpiresAt()),
                JdbcPipelineSql.instant(run.heartbeatAt()),
                run.fencingToken(),
                run.createdAt().toEpochMilli(),
                run.updatedAt().toEpochMilli(),
                JdbcPipelineSql.uuid(run.execution().parentRunId()),
                JdbcPipelineSql.uuid(run.execution().rootRunId()),
                JdbcPipelineSql.uuid(run.execution().parentStageRunId()),
                run.execution().callDepth(),
                run.execution().chainDepth(),
                JdbcPipelineSql.uuid(run.execution().chainTriggerId()),
                run.execution().parametersJson(),
                run.execution().outputsJson(),
                run.execution().concurrencyKey(),
                run.execution().queueState().name(),
                run.execution().priority(),
                JdbcPipelineSql.instant(run.execution().queuedAt()),
                JdbcPipelineSql.instant(run.execution().queueExpiresAt()),
                JdbcPipelineSql.instant(run.execution().chainEnqueuedAt()),
                run.execution().definitionRevision(),
                run.execution().definitionFormatVersion(),
                run.execution().executionMode().name());
    }
}
