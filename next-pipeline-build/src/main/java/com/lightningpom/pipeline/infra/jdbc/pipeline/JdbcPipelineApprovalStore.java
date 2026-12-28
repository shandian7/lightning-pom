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

import com.lightningpom.pipeline.core.pipeline.PipelineApproval;
import com.lightningpom.pipeline.core.pipeline.PipelineApprovalStatus;
import com.lightningpom.pipeline.core.pipeline.PipelineApprovalStore;
import com.lightningpom.pipeline.core.pipeline.PipelineApprovalVote;
import com.lightningpom.platform.infra.jdbc.DatabaseVendor;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/** JDBC persistence and compare-and-set decisions for pipeline approvals. */
public final class JdbcPipelineApprovalStore implements PipelineApprovalStore {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String COLUMNS =
            "tenant_id, id, stage_run_id, status, requested_at_epoch_millis, deadline_at_epoch_millis,"
                    + " approver_ids_json, decided_at_epoch_millis, decided_by, comment";
    private static final String SELECT_BY_STAGE =
            "SELECT " + COLUMNS + " FROM pipeline_approval WHERE tenant_id = ? AND stage_run_id = ?";
    private static final String SELECT_BY_ID =
            "SELECT " + COLUMNS + " FROM pipeline_approval WHERE tenant_id = ? AND id = ?";
    private static final String SELECT_DUE = "SELECT a." + COLUMNS.replace(", ", ", a.") + " FROM pipeline_approval a"
            + " JOIN pipeline_stage_run s ON s.tenant_id = a.tenant_id AND s.id = a.stage_run_id"
            + " JOIN pipeline_run r ON r.tenant_id = a.tenant_id AND r.id = s.run_id"
            + " WHERE a.status = 'PENDING' AND a.deadline_at_epoch_millis <= ?"
            + " AND s.status = 'WAITING_APPROVAL' AND r.status IN ('PAUSED','RUNNING')"
            + " ORDER BY a.deadline_at_epoch_millis LIMIT ?";
    private static final String INSERT_APPROVAL =
            "INSERT INTO pipeline_approval (tenant_id, id, stage_run_id, status, requested_at_epoch_millis,"
                    + " deadline_at_epoch_millis, approver_ids_json, decided_at_epoch_millis, decided_by, comment)"
                    + " SELECT ?, ?, ?, ?, ?, ?, ?, ?, ?, ? FROM pipeline_run r"
                    + " JOIN pipeline_stage_run s ON s.tenant_id = r.tenant_id AND s.run_id = r.id"
                    + " WHERE r.tenant_id = ? AND r.fencing_token = ?"
                    + " AND r.status IN ('QUEUED', 'RUNNING', 'PAUSED') AND s.id = ?";
    private static final String DECIDE_APPROVAL =
            "UPDATE pipeline_approval SET status = ?, decided_at_epoch_millis = ?, decided_by = ?,"
                    + " comment = ? WHERE tenant_id = ? AND stage_run_id = ? AND status = ?"
                    + " AND EXISTS (SELECT 1 FROM pipeline_stage_run s"
                    + " WHERE s.tenant_id = pipeline_approval.tenant_id AND s.id = pipeline_approval.stage_run_id"
                    + " AND s.status = 'WAITING_APPROVAL' AND EXISTS (SELECT 1 FROM pipeline_run r"
                    + " WHERE r.tenant_id = s.tenant_id AND r.id = s.run_id AND r.status IN ('PAUSED','RUNNING')"
                    + " AND r.fencing_token = ?)"
                    + " AND ((? = 'TIMED_OUT' AND deadline_at_epoch_millis <= ?)"
                    + " OR (? <> 'TIMED_OUT' AND deadline_at_epoch_millis >= ?)))";
    private static final String SELECT_VOTES = "SELECT tenant_id, approval_id, approver_id, decision, comment,"
            + " decided_at_epoch_millis FROM pipeline_approval_vote"
            + " WHERE tenant_id = ? AND approval_id = ? ORDER BY decided_at_epoch_millis, approver_id";
    private static final String SELECT_VOTE = "SELECT tenant_id, approval_id, approver_id, decision, comment,"
            + " decided_at_epoch_millis FROM pipeline_approval_vote"
            + " WHERE tenant_id = ? AND approval_id = ? AND approver_id = ?";
    private static final String INSERT_VOTE_MYSQL = "INSERT IGNORE INTO pipeline_approval_vote"
            + " (tenant_id, approval_id, approver_id, decision, comment, decided_at_epoch_millis)"
            + " VALUES (?, ?, ?, ?, ?, ?)";
    private static final String INSERT_VOTE_SQLITE = "INSERT INTO pipeline_approval_vote"
            + " (tenant_id, approval_id, approver_id, decision, comment, decided_at_epoch_millis)"
            + " VALUES (?, ?, ?, ?, ?, ?)"
            + " ON CONFLICT(tenant_id, approval_id, approver_id) DO NOTHING";
    private static final RowMapper<PipelineApprovalVote> VOTE_MAPPER = (row, index) -> mapVote(row);
    private static final RowMapper<PipelineApproval> MAPPER_ROW = (row, index) -> map(row);

    private final JdbcTemplate jdbc;
    private final String insertVote;

    public JdbcPipelineApprovalStore(JdbcTemplate jdbc) {
        this(jdbc, DatabaseVendor.SQLITE);
    }

    public JdbcPipelineApprovalStore(JdbcTemplate jdbc, DatabaseVendor vendor) {
        this.jdbc = jdbc;
        // PostgreSQL spells the ignored conflict like SQLite does; MySQL keeps INSERT IGNORE.
        this.insertVote = switch (vendor) {
            case MYSQL -> INSERT_VOTE_MYSQL;
            case SQLITE, POSTGRESQL -> INSERT_VOTE_SQLITE;
        };
    }

    @Override
    public Optional<PipelineApproval> find(UUID tenantId, UUID stageRunId) {
        return jdbc.query(SELECT_BY_STAGE, MAPPER_ROW, tenantId.toString(), stageRunId.toString()).stream()
                .findFirst();
    }

    @Override
    public Optional<PipelineApproval> findById(UUID tenantId, UUID approvalId) {
        return jdbc.query(SELECT_BY_ID, MAPPER_ROW, tenantId.toString(), approvalId.toString()).stream()
                .findFirst();
    }

    @Override
    public List<PipelineApproval> due(Instant now, int limit) {
        return jdbc.query(SELECT_DUE, MAPPER_ROW, now.toEpochMilli(), limit);
    }

    @Override
    public void create(PipelineApproval approval, long runToken) {
        String approvers;
        try {
            approvers = MAPPER.writeValueAsString(approval.approverIds());
        } catch (JacksonException invalid) {
            throw new IllegalStateException("pipeline approvers cannot be serialized", invalid);
        }
        jdbc.update(
                INSERT_APPROVAL,
                approval.tenantId().toString(),
                approval.id().toString(),
                approval.stageRunId().toString(),
                approval.status().name(),
                approval.requestedAt().toEpochMilli(),
                approval.deadlineAt().toEpochMilli(),
                approvers,
                instant(approval.decidedAt()),
                approval.decidedBy(),
                approval.comment(),
                approval.tenantId().toString(),
                runToken,
                approval.stageRunId().toString());
    }

    @Override
    public List<PipelineApprovalVote> votes(UUID tenantId, UUID approvalId) {
        return jdbc.query(SELECT_VOTES, VOTE_MAPPER, tenantId.toString(), approvalId.toString());
    }

    @Override
    public Optional<PipelineApprovalVote> findVote(UUID tenantId, UUID approvalId, UUID approverId) {
        return jdbc
                .query(SELECT_VOTE, VOTE_MAPPER, tenantId.toString(), approvalId.toString(), approverId.toString())
                .stream()
                .findFirst();
    }

    @Override
    public boolean castVote(PipelineApprovalVote vote) {
        return jdbc.update(
                        insertVote,
                        vote.tenantId().toString(),
                        vote.approvalId().toString(),
                        vote.approverId().toString(),
                        vote.decision().name(),
                        vote.comment(),
                        vote.decidedAt().toEpochMilli())
                == 1;
    }

    @Override
    public boolean decide(
            UUID tenantId,
            UUID stageRunId,
            PipelineApprovalStatus expected,
            PipelineApprovalStatus decision,
            String decidedBy,
            String comment,
            Instant now,
            long runToken) {
        return jdbc.update(
                        DECIDE_APPROVAL,
                        decision.name(),
                        now.toEpochMilli(),
                        decidedBy,
                        comment,
                        tenantId.toString(),
                        stageRunId.toString(),
                        expected.name(),
                        runToken,
                        decision.name(),
                        now.toEpochMilli(),
                        decision.name(),
                        now.toEpochMilli())
                == 1;
    }

    private static PipelineApprovalVote mapVote(ResultSet row) throws SQLException {
        return new PipelineApprovalVote(
                UUID.fromString(row.getString("tenant_id")),
                UUID.fromString(row.getString("approval_id")),
                UUID.fromString(row.getString("approver_id")),
                PipelineApprovalVote.Decision.valueOf(row.getString("decision")),
                row.getString("comment"),
                Instant.ofEpochMilli(row.getLong("decided_at_epoch_millis")));
    }

    private static PipelineApproval map(ResultSet row) throws SQLException {
        try {
            UUID[] approvers = MAPPER.readValue(row.getString("approver_ids_json"), UUID[].class);
            return new PipelineApproval(
                    UUID.fromString(row.getString("id")),
                    UUID.fromString(row.getString("tenant_id")),
                    UUID.fromString(row.getString("stage_run_id")),
                    PipelineApprovalStatus.valueOf(row.getString("status")),
                    Instant.ofEpochMilli(row.getLong("requested_at_epoch_millis")),
                    Instant.ofEpochMilli(row.getLong("deadline_at_epoch_millis")),
                    List.of(approvers),
                    instant(row, "decided_at_epoch_millis"),
                    row.getString("decided_by"),
                    row.getString("comment"));
        } catch (JacksonException | IllegalArgumentException invalid) {
            throw new IllegalStateException("stored pipeline approval is invalid", invalid);
        }
    }

    private static Long instant(Instant at) {
        return at == null ? null : at.toEpochMilli();
    }

    private static Instant instant(ResultSet row, String column) throws SQLException {
        long value = row.getLong(column);
        return row.wasNull() ? null : Instant.ofEpochMilli(value);
    }
}
