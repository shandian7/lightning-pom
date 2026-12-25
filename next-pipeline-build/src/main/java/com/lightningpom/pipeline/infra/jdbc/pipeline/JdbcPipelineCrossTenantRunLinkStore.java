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
import com.lightningpom.pipeline.core.pipeline.PipelineCrossTenantRunLink;
import com.lightningpom.pipeline.core.pipeline.PipelineCrossTenantRunLinkStore;
import com.lightningpom.platform.infra.jdbc.ConstraintViolations;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

/** JDBC persistence for cross-tenant lineage and leased result delivery. */
public class JdbcPipelineCrossTenantRunLinkStore implements PipelineCrossTenantRunLinkStore {

    private static final String COLUMNS =
            "id, parent_tenant_id, parent_run_id, parent_stage_run_id, parent_definition_id,"
                    + " child_tenant_id, child_run_id, child_definition_id, grant_id, instance_key, call_depth,"
                    + " mode, state, attempts, next_attempt_at_epoch_millis, claim_token,"
                    + " claim_expires_at_epoch_millis, last_error, applied_at_epoch_millis,"
                    + " created_at_epoch_millis, updated_at_epoch_millis";
    private static final String SELECT_BY_PARENT = "SELECT " + COLUMNS
            + " FROM pipeline_cross_tenant_run_link"
            + " WHERE parent_tenant_id = ? AND parent_run_id = ? AND parent_stage_run_id = ?";
    private static final String SELECT_BY_CHILD =
            "SELECT " + COLUMNS + " FROM pipeline_cross_tenant_run_link WHERE child_tenant_id = ? AND child_run_id = ?";
    private static final String SELECT_BY_PARENT_RUN = "SELECT " + COLUMNS
            + " FROM pipeline_cross_tenant_run_link"
            + " WHERE parent_tenant_id = ? AND parent_run_id = ? ORDER BY created_at_epoch_millis, id";
    private static final String SELECT_DUE = "SELECT l." + COLUMNS.replace(", ", ", l.")
            + " FROM pipeline_cross_tenant_run_link l"
            + " JOIN pipeline_run c ON c.tenant_id = l.child_tenant_id AND c.id = l.child_run_id"
            + " WHERE l.mode = 'ASYNC'"
            + " AND (l.state = 'PENDING' OR (l.state = 'CLAIMED' AND l.claim_expires_at_epoch_millis <= ?))"
            + " AND l.next_attempt_at_epoch_millis <= ?"
            + " AND c.status IN ('SUCCEEDED','FAILED','CANCELLED','PARTIAL','ABNORMAL')"
            + " ORDER BY l.next_attempt_at_epoch_millis, l.created_at_epoch_millis, l.id LIMIT ?";
    private static final String INSERT = "INSERT INTO pipeline_cross_tenant_run_link (" + COLUMNS
            + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
    private static final String CLAIM = "UPDATE pipeline_cross_tenant_run_link"
            + " SET state = 'CLAIMED', claim_token = ?, claim_expires_at_epoch_millis = ?,"
            + " attempts = attempts + 1, updated_at_epoch_millis = ?"
            + " WHERE parent_tenant_id = ? AND parent_run_id = ? AND parent_stage_run_id = ?"
            + " AND mode = 'ASYNC'"
            + " AND ((state = 'PENDING' AND next_attempt_at_epoch_millis <= ?)"
            + " OR (state = 'CLAIMED' AND claim_expires_at_epoch_millis <= ?))";
    private static final String RETRY = "UPDATE pipeline_cross_tenant_run_link"
            + " SET state = 'PENDING', claim_token = NULL, claim_expires_at_epoch_millis = NULL,"
            + " last_error = ?, next_attempt_at_epoch_millis = ?, updated_at_epoch_millis = ?"
            + " WHERE parent_tenant_id = ? AND parent_run_id = ? AND parent_stage_run_id = ?"
            + " AND state = 'CLAIMED' AND claim_token = ?";
    private static final String APPLIED = "UPDATE pipeline_cross_tenant_run_link"
            + " SET state = 'APPLIED', claim_token = NULL, claim_expires_at_epoch_millis = NULL,"
            + " last_error = NULL, applied_at_epoch_millis = ?, updated_at_epoch_millis = ?"
            + " WHERE parent_tenant_id = ? AND parent_run_id = ? AND parent_stage_run_id = ?"
            + " AND state = 'CLAIMED' AND claim_token = ?";
    private static final String FAILED = "UPDATE pipeline_cross_tenant_run_link"
            + " SET state = 'FAILED', claim_token = NULL, claim_expires_at_epoch_millis = NULL,"
            + " last_error = ?, updated_at_epoch_millis = ?"
            + " WHERE parent_tenant_id = ? AND parent_run_id = ? AND parent_stage_run_id = ?"
            + " AND state = 'CLAIMED' AND claim_token = ?";
    private static final String MARK_APPLIED = "UPDATE pipeline_cross_tenant_run_link"
            + " SET state = 'APPLIED', claim_token = NULL, claim_expires_at_epoch_millis = NULL,"
            + " last_error = NULL, applied_at_epoch_millis = ?, updated_at_epoch_millis = ?"
            + " WHERE parent_tenant_id = ? AND parent_run_id = ? AND parent_stage_run_id = ?"
            + " AND mode = 'SYNC' AND state = 'PENDING'";
    private static final RowMapper<PipelineCrossTenantRunLink> MAPPER = (row, index) -> map(row);

    private final JdbcTemplate jdbc;

    public JdbcPipelineCrossTenantRunLinkStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public PipelineCrossTenantRunLink link(PipelineCrossTenantRunLink link) {
        try {
            jdbc.update(
                    INSERT,
                    link.id().toString(),
                    link.parentTenantId().toString(),
                    link.parentRunId().toString(),
                    link.parentStageRunId().toString(),
                    link.parentDefinitionId().toString(),
                    link.childTenantId().toString(),
                    link.childRunId().toString(),
                    link.childDefinitionId().toString(),
                    link.grantId().toString(),
                    link.instanceKey(),
                    link.callDepth(),
                    link.mode().name(),
                    link.state().name(),
                    link.attempts(),
                    link.nextAttemptAt().toEpochMilli(),
                    link.claimToken(),
                    instant(link.claimExpiresAt()),
                    link.lastError(),
                    instant(link.appliedAt()),
                    link.createdAt().toEpochMilli(),
                    link.updatedAt().toEpochMilli());
            return link;
        } catch (DataAccessException conflict) {
            if (!ConstraintViolations.isUniqueViolation(conflict)) {
                throw conflict;
            }
            PipelineCrossTenantRunLink existing = find(
                            link.parentTenantId(), link.parentRunId(), link.parentStageRunId())
                    .orElseGet(() -> findByChild(link.childTenantId(), link.childRunId())
                            .orElseThrow(() ->
                                    new PipelineConflictException("cross-tenant run link id is already used", null)));
            if (!sameRelationship(link, existing)) {
                throw new PipelineConflictException(
                        "cross-tenant run link conflicts with an existing relationship", null);
            }
            return existing;
        }
    }

    @Override
    public Optional<PipelineCrossTenantRunLink> find(UUID parentTenantId, UUID parentRunId, UUID parentStageRunId) {
        return jdbc
                .query(
                        SELECT_BY_PARENT,
                        MAPPER,
                        parentTenantId.toString(),
                        parentRunId.toString(),
                        parentStageRunId.toString())
                .stream()
                .findFirst();
    }

    @Override
    public Optional<PipelineCrossTenantRunLink> findByChild(UUID childTenantId, UUID childRunId) {
        return jdbc.query(SELECT_BY_CHILD, MAPPER, childTenantId.toString(), childRunId.toString()).stream()
                .findFirst();
    }

    @Override
    public List<PipelineCrossTenantRunLink> linksByParent(UUID parentTenantId, UUID parentRunId) {
        return jdbc.query(SELECT_BY_PARENT_RUN, MAPPER, parentTenantId.toString(), parentRunId.toString());
    }

    @Override
    public List<PipelineCrossTenantRunLink> due(Instant now, int limit) {
        return jdbc.query(SELECT_DUE, MAPPER, now.toEpochMilli(), now.toEpochMilli(), limit);
    }

    @Override
    public boolean claim(
            UUID parentTenantId,
            UUID parentRunId,
            UUID parentStageRunId,
            String token,
            Instant expiresAt,
            Instant now) {
        return jdbc.update(
                        CLAIM,
                        token,
                        expiresAt.toEpochMilli(),
                        now.toEpochMilli(),
                        parentTenantId.toString(),
                        parentRunId.toString(),
                        parentStageRunId.toString(),
                        now.toEpochMilli(),
                        now.toEpochMilli())
                == 1;
    }

    @Override
    public boolean retry(
            UUID parentTenantId,
            UUID parentRunId,
            UUID parentStageRunId,
            String token,
            String lastError,
            Instant nextAttemptAt,
            Instant now) {
        return jdbc.update(
                        RETRY,
                        JdbcPipelineSql.bounded(lastError),
                        nextAttemptAt.toEpochMilli(),
                        now.toEpochMilli(),
                        parentTenantId.toString(),
                        parentRunId.toString(),
                        parentStageRunId.toString(),
                        token)
                == 1;
    }

    @Override
    public boolean applied(UUID parentTenantId, UUID parentRunId, UUID parentStageRunId, String token, Instant now) {
        return jdbc.update(
                        APPLIED,
                        now.toEpochMilli(),
                        now.toEpochMilli(),
                        parentTenantId.toString(),
                        parentRunId.toString(),
                        parentStageRunId.toString(),
                        token)
                == 1;
    }

    @Override
    public boolean failed(
            UUID parentTenantId, UUID parentRunId, UUID parentStageRunId, String token, String lastError, Instant now) {
        return jdbc.update(
                        FAILED,
                        JdbcPipelineSql.bounded(lastError),
                        now.toEpochMilli(),
                        parentTenantId.toString(),
                        parentRunId.toString(),
                        parentStageRunId.toString(),
                        token)
                == 1;
    }

    @Override
    public boolean markApplied(UUID parentTenantId, UUID parentRunId, UUID parentStageRunId, Instant now) {
        return jdbc.update(
                        MARK_APPLIED,
                        now.toEpochMilli(),
                        now.toEpochMilli(),
                        parentTenantId.toString(),
                        parentRunId.toString(),
                        parentStageRunId.toString())
                == 1;
    }

    private static boolean sameRelationship(PipelineCrossTenantRunLink left, PipelineCrossTenantRunLink right) {
        return left.parentTenantId().equals(right.parentTenantId())
                && left.parentRunId().equals(right.parentRunId())
                && left.parentStageRunId().equals(right.parentStageRunId())
                && left.parentDefinitionId().equals(right.parentDefinitionId())
                && left.childTenantId().equals(right.childTenantId())
                && left.childRunId().equals(right.childRunId())
                && left.childDefinitionId().equals(right.childDefinitionId())
                && left.grantId().equals(right.grantId())
                && left.instanceKey().equals(right.instanceKey())
                && left.callDepth() == right.callDepth()
                && left.mode() == right.mode();
    }

    private static PipelineCrossTenantRunLink map(ResultSet row) throws SQLException {
        return new PipelineCrossTenantRunLink(
                UUID.fromString(row.getString("id")),
                UUID.fromString(row.getString("parent_tenant_id")),
                UUID.fromString(row.getString("parent_run_id")),
                UUID.fromString(row.getString("parent_stage_run_id")),
                UUID.fromString(row.getString("parent_definition_id")),
                UUID.fromString(row.getString("child_tenant_id")),
                UUID.fromString(row.getString("child_run_id")),
                UUID.fromString(row.getString("child_definition_id")),
                UUID.fromString(row.getString("grant_id")),
                row.getString("instance_key"),
                row.getInt("call_depth"),
                PipelineCrossTenantRunLink.Mode.valueOf(row.getString("mode")),
                PipelineCrossTenantRunLink.State.valueOf(row.getString("state")),
                row.getInt("attempts"),
                Instant.ofEpochMilli(row.getLong("next_attempt_at_epoch_millis")),
                row.getString("claim_token"),
                instant(row, "claim_expires_at_epoch_millis"),
                row.getString("last_error"),
                instant(row, "applied_at_epoch_millis"),
                Instant.ofEpochMilli(row.getLong("created_at_epoch_millis")),
                Instant.ofEpochMilli(row.getLong("updated_at_epoch_millis")));
    }

    private static Long instant(Instant at) {
        return at == null ? null : at.toEpochMilli();
    }

    private static Instant instant(ResultSet row, String column) throws SQLException {
        long value = row.getLong(column);
        return row.wasNull() ? null : Instant.ofEpochMilli(value);
    }
}
