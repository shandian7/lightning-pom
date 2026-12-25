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
package com.lightningpom.asset.infra.jdbc.script;

import com.lightningpom.asset.core.script.ScriptRunStore;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.script.ScriptRun;
import com.lightningpom.core.script.ScriptRunStatus;
import com.lightningpom.platform.infra.jdbc.PagedQuery;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * The script-run history on the real engine.
 *
 * <p>The table is append-only, so the adapter has one write and one read. The read is newest first with the
 * id as a tie-break: two runs in the same millisecond are indistinguishable by time, and a page whose order
 * depends on the engine's row order is not a page anyone can page through.
 */
public class JdbcScriptRunStore implements ScriptRunStore {

    private static final String INSERT =
            "INSERT INTO script_run (tenant_id, id, script_id, agent_id, command_id, actor,"
                    + " started_at_epoch_millis, exit_code, status) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)";

    private static final String SELECT =
            "SELECT id, script_id, agent_id, command_id, actor, started_at_epoch_millis, exit_code, status"
                    + " FROM script_run WHERE tenant_id = ? AND script_id = ?"
                    + " ORDER BY started_at_epoch_millis DESC, id DESC LIMIT ?";

    private final JdbcTemplate jdbc;

    public JdbcScriptRunStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void record(ScriptRun run) {
        jdbc.update(
                INSERT,
                run.tenant().toString(),
                run.id().toString(),
                run.scriptId().toString(),
                run.agentId().toString(),
                run.commandId(),
                run.actor(),
                run.startedAt().toEpochMilli(),
                run.exitCode(),
                run.status().name());
    }

    @Override
    public List<ScriptRun> list(TenantId tenant, UUID scriptId, int limit) {
        return jdbc.query(SELECT, (rows, _) -> map(rows, tenant), tenant.toString(), scriptId.toString(), limit);
    }

    @Override
    public PageResult<ScriptRun> page(TenantId tenant, UUID scriptId, PageRequest request) {
        String predicate = " FROM script_run WHERE tenant_id = ? AND script_id = ?";
        List<Object> args = new ArrayList<>();
        args.add(tenant.toString());
        args.add(scriptId.toString());
        return PagedQuery.fetch(
                jdbc,
                "SELECT COUNT(*)" + predicate,
                "SELECT id, script_id, agent_id, command_id, actor, started_at_epoch_millis, exit_code, status"
                        + predicate + " ORDER BY started_at_epoch_millis DESC, id DESC LIMIT ? OFFSET ?",
                (rows, _) -> map(rows, tenant),
                request,
                args);
    }

    private static ScriptRun map(ResultSet rows, TenantId tenant) throws SQLException {
        int exit = rows.getInt("exit_code");
        Integer exitCode = rows.wasNull() ? null : exit;
        return new ScriptRun(
                UUID.fromString(rows.getString("id")),
                tenant,
                UUID.fromString(rows.getString("script_id")),
                new AgentId(UUID.fromString(rows.getString("agent_id"))),
                rows.getString("command_id"),
                rows.getString("actor"),
                Instant.ofEpochMilli(rows.getLong("started_at_epoch_millis")),
                exitCode,
                ScriptRunStatus.valueOf(rows.getString("status")));
    }
}
