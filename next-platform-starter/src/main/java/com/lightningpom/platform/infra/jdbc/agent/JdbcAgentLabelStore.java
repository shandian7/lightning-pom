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
package com.lightningpom.platform.infra.jdbc.agent;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentLabel;
import com.lightningpom.core.agent.AgentLabelStore;
import com.lightningpom.core.security.ResolvedScope;
import com.lightningpom.platform.infra.jdbc.ScopeSql;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

/** The agent_label rows; a save replaces the value and its timestamp for the same key. */
public class JdbcAgentLabelStore implements AgentLabelStore {

    private static final String COLUMNS = "tenant_id, agent_id, label_key, label_value, updated_at_epoch_millis";

    private static final String UPSERT_MYSQL = "INSERT INTO agent_label (" + COLUMNS + ") VALUES (?, ?, ?, ?, ?)"
            + " ON DUPLICATE KEY UPDATE label_value = VALUES(label_value),"
            + " updated_at_epoch_millis = VALUES(updated_at_epoch_millis)";

    private static final String UPSERT_SQLITE = "INSERT INTO agent_label (" + COLUMNS + ") VALUES (?, ?, ?, ?, ?)"
            + " ON CONFLICT(tenant_id, agent_id, label_key) DO UPDATE SET"
            + " label_value = excluded.label_value,"
            + " updated_at_epoch_millis = excluded.updated_at_epoch_millis";

    private static final String SELECT_ONE =
            "SELECT " + COLUMNS + " FROM agent_label WHERE tenant_id = ? AND agent_id = ? ORDER BY label_key";

    private static final String DELETE =
            "DELETE FROM agent_label WHERE tenant_id = ? AND agent_id = ? AND label_key = ?";

    private final JdbcTemplate jdbc;
    private final boolean mysql;

    public JdbcAgentLabelStore(JdbcTemplate jdbc, boolean mysql) {
        this.jdbc = jdbc;
        this.mysql = mysql;
    }

    @Override
    public List<AgentLabel> list(TenantId tenant, AgentId agentId) {
        return jdbc.query(SELECT_ONE, (rs, row) -> map(rs), tenant.toString(), agentId.toString());
    }

    @Override
    public List<AgentLabel> listAll(TenantId tenant, ResolvedScope scope, String callerId) {
        // Labels belong to agents: the AGENT scope key is agent_id (no owner column, SELF does not apply).
        ScopeSql scoped = ScopeSql.of(scope, callerId, "agent_id", null);
        String sql = "SELECT " + COLUMNS + " FROM agent_label WHERE tenant_id = ? AND " + scoped.sql()
                + " ORDER BY agent_id, label_key";
        List<Object> args = new ArrayList<>();
        args.add(tenant.toString());
        args.addAll(scoped.args());
        return jdbc.query(sql, (rs, row) -> map(rs), args.toArray());
    }

    @Override
    public void save(AgentLabel label) {
        jdbc.update(
                mysql ? UPSERT_MYSQL : UPSERT_SQLITE,
                label.tenant().toString(),
                label.agentId().toString(),
                label.key(),
                label.value(),
                label.updatedAt().toEpochMilli());
    }

    @Override
    public boolean delete(TenantId tenant, AgentId agentId, String key) {
        return jdbc.update(DELETE, tenant.toString(), agentId.toString(), key) > 0;
    }

    private static AgentLabel map(ResultSet rs) throws SQLException {
        return new AgentLabel(
                TenantId.parse(rs.getString("tenant_id")),
                new AgentId(UUID.fromString(rs.getString("agent_id"))),
                rs.getString("label_key"),
                rs.getString("label_value"),
                Instant.ofEpochMilli(rs.getLong("updated_at_epoch_millis")));
    }
}
