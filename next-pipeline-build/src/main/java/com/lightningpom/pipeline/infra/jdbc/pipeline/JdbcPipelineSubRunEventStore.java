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

import com.lightningpom.pipeline.core.pipeline.PipelineSubRunEvent;
import com.lightningpom.pipeline.core.pipeline.PipelineSubRunEventStore;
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

/** JDBC CAS persistence for asynchronous child-run completion events. */
public class JdbcPipelineSubRunEventStore implements PipelineSubRunEventStore {

    private static final String COLUMNS =
            "tenant_id, id, parent_run_id, parent_stage_run_id, sub_run_id, state, payload_json,"
                    + " claim_token, claim_expires_at_epoch_millis, applied_at_epoch_millis, created_at_epoch_millis";
    private static final String SELECT_EVENT = "SELECT " + COLUMNS + " FROM pipeline_subrun_event"
            + " WHERE tenant_id = ? AND parent_run_id = ? AND parent_stage_run_id = ? AND sub_run_id = ?";
    private static final String SELECT_DUE_EVENTS = "SELECT " + COLUMNS + " FROM pipeline_subrun_event"
            + " WHERE state = 'PENDING' OR (state = 'CLAIMED' AND claim_expires_at_epoch_millis <= ?)"
            + " ORDER BY created_at_epoch_millis, id LIMIT ?";
    private static final String INSERT_EVENT =
            "INSERT INTO pipeline_subrun_event (" + COLUMNS + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
    private static final String CLAIM_EVENT =
            "UPDATE pipeline_subrun_event SET state = 'CLAIMED', claim_token = ?, claim_expires_at_epoch_millis = ?"
                    + " WHERE tenant_id = ? AND id = ?"
                    + " AND (state = 'PENDING' OR (state = 'CLAIMED' AND claim_expires_at_epoch_millis <= ?))";
    private static final String APPLY_EVENT =
            "UPDATE pipeline_subrun_event SET state = 'APPLIED', applied_at_epoch_millis = ?, claim_token = NULL,"
                    + " claim_expires_at_epoch_millis = NULL WHERE tenant_id = ? AND id = ?"
                    + " AND state = 'CLAIMED' AND claim_token = ?";
    private static final String FAIL_EVENT = "UPDATE pipeline_subrun_event SET state = 'FAILED', claim_token = NULL,"
            + " claim_expires_at_epoch_millis = NULL WHERE tenant_id = ? AND id = ?"
            + " AND state = 'CLAIMED' AND claim_token = ?";
    private static final RowMapper<PipelineSubRunEvent> MAPPER_ROW = (row, index) -> map(row);

    private final JdbcTemplate jdbc;

    public JdbcPipelineSubRunEventStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<PipelineSubRunEvent> find(UUID tenantId, UUID parentRunId, UUID parentStageRunId, UUID subRunId) {
        return jdbc
                .query(
                        SELECT_EVENT,
                        MAPPER_ROW,
                        tenantId.toString(),
                        parentRunId.toString(),
                        parentStageRunId.toString(),
                        subRunId.toString())
                .stream()
                .findFirst();
    }

    @Override
    public List<PipelineSubRunEvent> due(Instant now, int limit) {
        return jdbc.query(SELECT_DUE_EVENTS, MAPPER_ROW, now.toEpochMilli(), limit);
    }

    @Override
    public boolean create(PipelineSubRunEvent event) {
        try {
            return jdbc.update(
                            INSERT_EVENT,
                            event.tenantId().toString(),
                            event.id().toString(),
                            event.parentRunId().toString(),
                            event.parentStageRunId().toString(),
                            event.subRunId().toString(),
                            event.state().name(),
                            event.payloadJson(),
                            event.claimToken(),
                            instant(event.claimExpiresAt()),
                            instant(event.appliedAt()),
                            event.createdAt().toEpochMilli())
                    == 1;
        } catch (DataAccessException conflict) {
            if (ConstraintViolations.isUniqueViolation(conflict)) {
                return false;
            }
            throw conflict;
        }
    }

    @Override
    public boolean claim(UUID tenantId, UUID id, String token, Instant expiresAt, Instant now) {
        return jdbc.update(
                        CLAIM_EVENT,
                        token,
                        expiresAt.toEpochMilli(),
                        tenantId.toString(),
                        id.toString(),
                        now.toEpochMilli())
                == 1;
    }

    @Override
    public boolean applied(UUID tenantId, UUID id, String token, Instant now) {
        return jdbc.update(APPLY_EVENT, now.toEpochMilli(), tenantId.toString(), id.toString(), token) == 1;
    }

    @Override
    public boolean failed(UUID tenantId, UUID id, String token, Instant now) {
        return jdbc.update(FAIL_EVENT, tenantId.toString(), id.toString(), token) == 1;
    }

    private static PipelineSubRunEvent map(ResultSet row) throws SQLException {
        return new PipelineSubRunEvent(
                UUID.fromString(row.getString("tenant_id")),
                UUID.fromString(row.getString("id")),
                UUID.fromString(row.getString("parent_run_id")),
                UUID.fromString(row.getString("parent_stage_run_id")),
                UUID.fromString(row.getString("sub_run_id")),
                PipelineSubRunEvent.State.valueOf(row.getString("state")),
                row.getString("payload_json"),
                row.getString("claim_token"),
                instant(row, "claim_expires_at_epoch_millis"),
                instant(row, "applied_at_epoch_millis"),
                Instant.ofEpochMilli(row.getLong("created_at_epoch_millis")));
    }

    private static Long instant(Instant at) {
        return at == null ? null : at.toEpochMilli();
    }

    private static Instant instant(ResultSet row, String column) throws SQLException {
        long value = row.getLong(column);
        return row.wasNull() ? null : Instant.ofEpochMilli(value);
    }
}
