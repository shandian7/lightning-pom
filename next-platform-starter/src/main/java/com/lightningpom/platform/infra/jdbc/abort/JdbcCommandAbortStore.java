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
package com.lightningpom.platform.infra.jdbc.abort;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.port.CommandAbortStore;
import com.lightningpom.platform.infra.jdbc.ConstraintViolations;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

/**
 * The cluster delivery's inbox: every instance sees the same instructions, which is the whole point of filing
 * them here rather than handing them to the socket this instance happens to hold.
 *
 * <p>The insert-then-update pair reads the same on both engines, for the reason the transfer ledger gives: an
 * upsert would be one more place where the two databases need different SQL. The update names the tenant in
 * its {@code WHERE}, so an id another tenant already filed is answered by zero rows rather than by rewriting
 * that tenant's decision.
 */
public class JdbcCommandAbortStore implements CommandAbortStore {

    private static final String COLUMNS =
            "command_id, tenant_id, agent_id, reason, requested_at_epoch_millis, state, state_at_epoch_millis,"
                    + " run_id, stage_run_id, attempt, ack_token, ack_required";

    private static final String INSERT =
            "INSERT INTO command_abort (" + COLUMNS + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

    private static final String UPDATE =
            "UPDATE command_abort SET agent_id = ?, reason = ?, requested_at_epoch_millis = ?,"
                    + " state = 'PENDING', state_at_epoch_millis = ?, run_id = ?, stage_run_id = ?,"
                    + " attempt = ?, ack_token = ?, ack_required = ?"
                    + " WHERE command_id = ? AND tenant_id = ?";

    private static final String SELECT_ONE =
            "SELECT " + COLUMNS + " FROM command_abort WHERE tenant_id = ? AND command_id = ?";

    private static final String MARK_DELIVERED =
            "UPDATE command_abort SET state = 'DELIVERED', state_at_epoch_millis = ?"
                    + " WHERE tenant_id = ? AND command_id = ? AND state = 'PENDING'";

    private static final String EXPIRE = "UPDATE command_abort SET state = 'EXPIRED', state_at_epoch_millis = ?"
            + " WHERE state = 'PENDING' AND requested_at_epoch_millis < ?";

    private static final String COLLECT_TERMINAL =
            "DELETE FROM command_abort WHERE state <> 'PENDING' AND state_at_epoch_millis < ?";

    private static final RowMapper<Instruction> MAPPER = JdbcCommandAbortStore::map;

    private final JdbcTemplate jdbc;

    public JdbcCommandAbortStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public boolean request(TenantId tenant, AgentId agent, String commandId, String reason, Instant at) {
        return request(tenant, agent, commandId, reason, at, null, null, 1, null, false);
    }

    @Override
    public boolean request(
            TenantId tenant,
            AgentId agent,
            String commandId,
            String reason,
            Instant at,
            String runId,
            String stageRunId,
            int attempt,
            String ackToken,
            boolean ackRequired) {
        String clipped = CommandAbortStore.clipToRow(reason);
        try {
            jdbc.update(
                    INSERT,
                    commandId,
                    tenant.toString(),
                    agent.toString(),
                    clipped,
                    at.toEpochMilli(),
                    InstructionState.PENDING.name(),
                    at.toEpochMilli(),
                    runId,
                    stageRunId,
                    attempt,
                    ackToken,
                    ackRequired);
            return true;
        } catch (DataAccessException existing) {
            if (!ConstraintViolations.isUniqueViolation(existing)) {
                throw existing;
            }
            return jdbc.update(
                            UPDATE,
                            agent.toString(),
                            clipped,
                            at.toEpochMilli(),
                            at.toEpochMilli(),
                            runId,
                            stageRunId,
                            attempt,
                            ackToken,
                            ackRequired,
                            commandId,
                            tenant.toString())
                    > 0;
        }
    }

    @Override
    public Optional<Instruction> find(TenantId tenant, String commandId) {
        return jdbc.query(SELECT_ONE, MAPPER, tenant.toString(), commandId).stream()
                .findFirst();
    }

    @Override
    public boolean markDelivered(TenantId tenant, String commandId, Instant at) {
        // The state test is in the WHERE, so a row another pass already took is answered by zero rows rather
        // than by a second delivery being reported for it.
        return jdbc.update(MARK_DELIVERED, at.toEpochMilli(), tenant.toString(), commandId) > 0;
    }

    @Override
    public int collect(Instant now, Duration keep) {
        long cutoff = now.minus(keep).toEpochMilli();
        int expired = jdbc.update(EXPIRE, now.toEpochMilli(), cutoff);
        jdbc.update(COLLECT_TERMINAL, cutoff);
        return expired;
    }

    private static Instruction map(ResultSet rs, int row) throws SQLException {
        return new Instruction(
                TenantId.parse(rs.getString("tenant_id")),
                AgentId.parse(rs.getString("agent_id")),
                rs.getString("command_id"),
                rs.getString("reason"),
                Instant.ofEpochMilli(rs.getLong("requested_at_epoch_millis")),
                InstructionState.valueOf(rs.getString("state")),
                Instant.ofEpochMilli(rs.getLong("state_at_epoch_millis")),
                rs.getString("run_id"),
                rs.getString("stage_run_id"),
                rs.getInt("attempt"),
                rs.getString("ack_token"),
                rs.getBoolean("ack_required"));
    }
}
