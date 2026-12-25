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
package com.lightningpom.gateway.infra.jdbc.session;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.port.AgentSessionTaskStore;
import com.lightningpom.core.port.AgentSessionTaskStore.FailureKind;
import com.lightningpom.core.port.AgentSessionTaskStore.NewTask;
import com.lightningpom.core.port.AgentSessionTaskStore.State;
import com.lightningpom.core.port.AgentSessionTaskStore.Task;
import com.lightningpom.core.port.AgentSessionTaskStore.Type;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

/** JDBC-backed leased task queue for cluster agent-session work. */
public final class JdbcAgentSessionTaskStore implements AgentSessionTaskStore {

    private static final String COLUMNS =
            "id, tenant_id, agent_id, task_type, origin_instance_id, target_instance_id, session_id, generation,"
                    + " state, priority, payload_ciphertext, payload_key_version, result_ciphertext, result_key_version,"
                    + " failure_kind, created_at_epoch_millis, due_at_epoch_millis, lease_until_epoch_millis,"
                    + " finished_at_epoch_millis";

    private static final String INSERT = "INSERT INTO agent_session_task (" + COLUMNS + ") VALUES ("
            + "?, ?, ?, ?, ?, ?, ?, ?, 'PENDING', ?, ?, ?, NULL, NULL, NULL, ?, ?, NULL, NULL)";

    private static final String SELECT_ONE = "SELECT " + COLUMNS + " FROM agent_session_task WHERE id = ?";

    private static final String SELECT_DUE = "SELECT " + COLUMNS + " FROM agent_session_task"
            + " WHERE target_instance_id = ? AND state = 'PENDING' AND due_at_epoch_millis <= ?"
            + " ORDER BY priority, due_at_epoch_millis LIMIT ?";

    private static final String CLAIM = "UPDATE agent_session_task SET state = 'LEASED', lease_until_epoch_millis = ?"
            + " WHERE id = ? AND state = 'PENDING' AND due_at_epoch_millis <= ?";

    private static final String RENEW_LEASE = "UPDATE agent_session_task SET lease_until_epoch_millis = ?"
            + " WHERE id = ? AND target_instance_id = ? AND state = 'LEASED'";

    private static final String SUCCEED = "UPDATE agent_session_task SET state = 'SUCCEEDED',"
            + " result_ciphertext = ?, result_key_version = ?, finished_at_epoch_millis = ?"
            + " WHERE id = ? AND target_instance_id = ? AND state = 'LEASED'";

    private static final String FAIL = "UPDATE agent_session_task SET state = 'FAILED', failure_kind = ?,"
            + " finished_at_epoch_millis = ? WHERE id = ? AND target_instance_id = ? AND state = 'LEASED'";

    // The refusal form: the machine's own answer (code/field/reason) rides in the result columns so the
    // origin can rebuild the same exception the local path throws instead of recording a timeout.
    private static final String FAIL_WITH_DETAIL = "UPDATE agent_session_task SET state = 'FAILED',"
            + " failure_kind = ?, result_ciphertext = ?, result_key_version = ?, finished_at_epoch_millis = ?"
            + " WHERE id = ? AND target_instance_id = ? AND state = 'LEASED'";

    private static final String CANCEL = "UPDATE agent_session_task SET state = 'CANCELLED',"
            + " finished_at_epoch_millis = ? WHERE id = ? AND state = 'PENDING'";

    private static final String SELECT_TERMINAL = "SELECT " + COLUMNS + " FROM agent_session_task"
            + " WHERE origin_instance_id = ? AND state IN ('SUCCEEDED', 'FAILED', 'CANCELLED')"
            + " ORDER BY finished_at_epoch_millis LIMIT ?";

    private static final String ACK = "DELETE FROM agent_session_task WHERE id = ?";

    private static final String EXPIRE_PENDING = "UPDATE agent_session_task SET state = 'FAILED',"
            + " failure_kind = 'AGENT_UNREACHABLE', finished_at_epoch_millis = ?"
            + " WHERE state = 'PENDING' AND due_at_epoch_millis < ?";

    private static final String EXPIRE_LEASED = "UPDATE agent_session_task SET state = 'FAILED',"
            + " failure_kind = 'RESULT_LOST', finished_at_epoch_millis = ?"
            + " WHERE state = 'LEASED' AND lease_until_epoch_millis < ?";

    private static final String SWEEP = "DELETE FROM agent_session_task"
            + " WHERE state IN ('SUCCEEDED', 'FAILED', 'CANCELLED') AND finished_at_epoch_millis < ?";

    private final JdbcTemplate jdbc;

    public JdbcAgentSessionTaskStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public UUID enqueue(NewTask task) {
        jdbc.update(
                INSERT,
                task.id().toString(),
                task.tenant().toString(),
                task.agent().toString(),
                task.type().name(),
                task.originInstanceId(),
                task.targetInstanceId(),
                task.sessionId(),
                task.generation(),
                task.priority(),
                task.payload().ciphertext(),
                task.payload().keyVersion(),
                task.createdAt().toEpochMilli(),
                task.dueAt().toEpochMilli());
        return task.id();
    }

    @Override
    public Optional<Task> find(UUID id) {
        return jdbc.query(SELECT_ONE, MAPPER, id.toString()).stream().findFirst();
    }

    @Override
    public List<Task> dueForOwner(String ownerInstanceId, Instant now, int limit) {
        return jdbc.query(SELECT_DUE, MAPPER, ownerInstanceId, now.toEpochMilli(), limit);
    }

    @Override
    public boolean claim(UUID id, String ownerInstanceId, Instant now, Instant leaseUntil) {
        return jdbc.update(CLAIM, leaseUntil.toEpochMilli(), id.toString(), now.toEpochMilli()) == 1;
    }

    @Override
    public boolean renewLease(UUID id, String ownerInstanceId, Instant leaseUntil) {
        return jdbc.update(RENEW_LEASE, leaseUntil.toEpochMilli(), id.toString(), ownerInstanceId) == 1;
    }

    @Override
    public boolean succeed(UUID id, String ownerInstanceId, SealedSecret result, Instant finishedAt) {
        return jdbc.update(
                        SUCCEED,
                        result.ciphertext(),
                        result.keyVersion(),
                        finishedAt.toEpochMilli(),
                        id.toString(),
                        ownerInstanceId)
                == 1;
    }

    @Override
    public boolean fail(UUID id, String ownerInstanceId, FailureKind failure, Instant finishedAt) {
        return jdbc.update(FAIL, failure.name(), finishedAt.toEpochMilli(), id.toString(), ownerInstanceId) == 1;
    }

    @Override
    public boolean fail(UUID id, String ownerInstanceId, FailureKind failure, SealedSecret detail, Instant finishedAt) {
        if (detail == null) {
            return fail(id, ownerInstanceId, failure, finishedAt);
        }
        return jdbc.update(
                        FAIL_WITH_DETAIL,
                        failure.name(),
                        detail.ciphertext(),
                        detail.keyVersion(),
                        finishedAt.toEpochMilli(),
                        id.toString(),
                        ownerInstanceId)
                == 1;
    }

    @Override
    public boolean cancelIfPending(UUID id, Instant now) {
        return jdbc.update(CANCEL, now.toEpochMilli(), id.toString()) == 1;
    }

    @Override
    public List<Task> terminalForOrigin(String originInstanceId, int limit) {
        return jdbc.query(SELECT_TERMINAL, MAPPER, originInstanceId, limit);
    }

    @Override
    public void acknowledge(UUID id) {
        jdbc.update(ACK, id.toString());
    }

    @Override
    public int expire(Instant now) {
        return jdbc.update(EXPIRE_PENDING, now.toEpochMilli(), now.toEpochMilli())
                + jdbc.update(EXPIRE_LEASED, now.toEpochMilli(), now.toEpochMilli());
    }

    @Override
    public int sweep(Instant cutoff) {
        return jdbc.update(SWEEP, cutoff.toEpochMilli());
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? null : Instant.ofEpochMilli(value);
    }

    private static final RowMapper<Task> MAPPER = (rs, _) -> {
        String resultCiphertext = rs.getString("result_ciphertext");
        SealedSecret result =
                resultCiphertext == null ? null : new SealedSecret(resultCiphertext, rs.getInt("result_key_version"));
        String failure = rs.getString("failure_kind");
        return new Task(
                UUID.fromString(rs.getString("id")),
                TenantId.parse(rs.getString("tenant_id")),
                AgentId.parse(rs.getString("agent_id")),
                Type.valueOf(rs.getString("task_type")),
                rs.getString("origin_instance_id"),
                rs.getString("target_instance_id"),
                rs.getString("session_id"),
                rs.getLong("generation"),
                State.valueOf(rs.getString("state")),
                rs.getInt("priority"),
                new SealedSecret(rs.getString("payload_ciphertext"), rs.getInt("payload_key_version")),
                result,
                failure == null ? null : FailureKind.valueOf(failure),
                instant(rs, "created_at_epoch_millis"),
                instant(rs, "due_at_epoch_millis"),
                instant(rs, "lease_until_epoch_millis"),
                instant(rs, "finished_at_epoch_millis"));
    };
}
