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
import com.lightningpom.core.port.RunningCommandStore;
import com.lightningpom.platform.infra.jdbc.ConstraintViolations;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

/**
 * The clustered delivery's mirror: one table every instance reads, which is the point of it. The instance that
 * holds the socket writes the machine's own words; the instance that answers an operator reads them.
 */
public class JdbcRunningCommandStore implements RunningCommandStore {

    private static final String COLUMNS =
            "tenant_id, command_id, agent_id, first_reported_at_epoch_millis, reported_at_epoch_millis";

    private static final String INSERT = "INSERT INTO command_running (" + COLUMNS + ") VALUES (?, ?, ?, ?, ?)";

    // The refresh names the tenant in the WHERE like every other row-level write here, and deliberately does not
    // move first_reported_at: that column answers "how long has this been going", and the beat would reset it
    // every fifteen seconds if it did.
    private static final String REFRESH = "UPDATE command_running SET agent_id = ?, reported_at_epoch_millis = ?"
            + " WHERE tenant_id = ? AND command_id = ?";

    private static final String SELECT_FOR_AGENT =
            "SELECT " + COLUMNS + " FROM command_running WHERE tenant_id = ? AND agent_id = ?"
                    + " ORDER BY first_reported_at_epoch_millis ASC, command_id ASC LIMIT ?";

    private static final String DROP_FOR_AGENT = "DELETE FROM command_running WHERE tenant_id = ? AND agent_id = ?";

    private static final String COLLECT = "DELETE FROM command_running WHERE reported_at_epoch_millis < ?";

    private static final RowMapper<Running> MAPPER = JdbcRunningCommandStore::map;

    private final JdbcTemplate jdbc;

    public JdbcRunningCommandStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void report(TenantId tenant, AgentId agent, List<String> commandIds, Instant at) {
        // Set membership rather than a union: a machine that stopped naming an id stopped running it, and a row
        // left behind would keep telling an operator that the box is busy. Rebuilding this agent's rows from
        // the report is the same single claim the memory adapter makes.
        if (commandIds.isEmpty()) {
            jdbc.update(DROP_FOR_AGENT, tenant.toString(), agent.toString());
        } else {
            List<Object> args = new ArrayList<>();
            args.add(tenant.toString());
            args.add(agent.toString());
            args.addAll(commandIds);
            jdbc.update(
                    DROP_FOR_AGENT + " AND command_id NOT IN (" + "?,".repeat(commandIds.size() - 1) + "?)",
                    args.toArray());
        }
        for (String commandId : commandIds) {
            try {
                jdbc.update(
                        INSERT, tenant.toString(), commandId, agent.toString(), at.toEpochMilli(), at.toEpochMilli());
            } catch (DataAccessException existing) {
                if (!ConstraintViolations.isUniqueViolation(existing)) {
                    throw existing;
                }
                jdbc.update(REFRESH, agent.toString(), at.toEpochMilli(), tenant.toString(), commandId);
            }
        }
    }

    @Override
    public List<Running> list(TenantId tenant, AgentId agent, int limit) {
        return jdbc.query(SELECT_FOR_AGENT, MAPPER, tenant.toString(), agent.toString(), limit);
    }

    @Override
    public int collect(Instant now, Duration keep) {
        return jdbc.update(COLLECT, now.minus(keep).toEpochMilli());
    }

    private static Running map(ResultSet row, int number) throws SQLException {
        return new Running(
                TenantId.parse(row.getString("tenant_id")),
                AgentId.parse(row.getString("agent_id")),
                row.getString("command_id"),
                Instant.ofEpochMilli(row.getLong("first_reported_at_epoch_millis")),
                Instant.ofEpochMilli(row.getLong("reported_at_epoch_millis")));
    }
}
