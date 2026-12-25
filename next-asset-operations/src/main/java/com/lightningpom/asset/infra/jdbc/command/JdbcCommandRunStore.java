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
package com.lightningpom.asset.infra.jdbc.command;

import com.lightningpom.asset.core.command.CommandRun;
import com.lightningpom.asset.core.command.CommandRunStore;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.command.CommandRunStatus;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * The asynchronous run rows. Two facts live only here: the terminal compare-and-set and the retention sweep.
 */
public class JdbcCommandRunStore implements CommandRunStore {

    private static final String COLUMNS =
            "tenant_id, id, agent_id, actor, command_id, script_id, status, failure_reason, exit_code,"
                    + " stdout_sha256, stdout_bytes, stderr_sha256, stderr_bytes, truncated, output_incomplete,"
                    + " environment_dropped, policy_id, cwd_root_id, cwd_relative, env_names, env_sha256,"
                    + " refusal_code, refusal_field, created_at_epoch_millis, started_at_epoch_millis,"
                    + " finished_at_epoch_millis";

    private static final String INSERT = "INSERT INTO command_run (" + COLUMNS
            + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

    private static final String SELECT_ONE = "SELECT " + COLUMNS + " FROM command_run WHERE tenant_id = ? AND id = ?";

    private static final String SELECT_MANY_BASE =
            "SELECT " + COLUMNS + " FROM command_run WHERE tenant_id = ? AND id IN (";

    private static final String MARK_RUNNING = "UPDATE command_run SET status = 'RUNNING', started_at_epoch_millis = ?"
            + " WHERE tenant_id = ? AND id = ? AND status = 'QUEUED'";

    private static final String FINISH =
            "UPDATE command_run SET status = ?, failure_reason = ?, exit_code = ?, stdout_sha256 = ?,"
                    + " stdout_bytes = ?, stderr_sha256 = ?, stderr_bytes = ?, truncated = ?, output_incomplete = ?,"
                    + " policy_id = ?, cwd_root_id = ?, cwd_relative = ?, env_names = ?, env_sha256 = ?,"
                    + " refusal_code = ?, refusal_field = ?, finished_at_epoch_millis = ?"
                    + " WHERE tenant_id = ? AND id = ? AND status IN ('QUEUED', 'RUNNING')";

    private static final String COLLECT = "DELETE FROM command_run WHERE tenant_id = ?"
            + " AND status IN ('SUCCEEDED', 'FAILED', 'ABORTED', 'TIMED_OUT')"
            + " AND finished_at_epoch_millis < ?";

    private final JdbcTemplate jdbc;

    public JdbcCommandRunStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public CommandRun create(CommandRun run) {
        jdbc.update(
                INSERT,
                run.tenant().toString(),
                run.id().toString(),
                run.agent().toString(),
                run.actor(),
                run.commandId(),
                run.scriptId() == null ? null : run.scriptId().toString(),
                run.status().name(),
                run.failureReason(),
                run.exitCode(),
                run.stdoutSha256(),
                run.stdoutBytes(),
                run.stderrSha256(),
                run.stderrBytes(),
                run.truncated(),
                run.outputIncomplete(),
                run.environmentDropped(),
                run.policyId(),
                run.cwdRootId(),
                run.cwdRelative(),
                names(run.envNames()),
                run.envSha256(),
                run.refusalCode(),
                run.refusalField(),
                run.createdAt().toEpochMilli(),
                instant(run.startedAt()),
                instant(run.finishedAt()));
        return run;
    }

    @Override
    public Optional<CommandRun> find(TenantId tenant, UUID id) {
        return jdbc.query(SELECT_ONE, this::map, tenant.toString(), id.toString()).stream()
                .findFirst();
    }

    @Override
    public List<CommandRun> findMany(TenantId tenant, Collection<UUID> ids) {
        if (ids.isEmpty()) {
            return List.of();
        }
        String placeholders = String.join(", ", Collections.nCopies(ids.size(), "?"));
        List<Object> args = new ArrayList<>();
        args.add(tenant.toString());
        for (UUID id : ids) {
            args.add(id.toString());
        }
        return jdbc.query(SELECT_MANY_BASE + placeholders + ")", this::map, args.toArray());
    }

    @Override
    public boolean markRunning(TenantId tenant, UUID id, Instant startedAt) {
        return jdbc.update(MARK_RUNNING, startedAt.toEpochMilli(), tenant.toString(), id.toString()) == 1;
    }

    @Override
    public boolean finish(
            TenantId tenant,
            UUID id,
            CommandRunStatus status,
            String failureReason,
            Integer exitCode,
            String stdoutSha256,
            int stdoutBytes,
            String stderrSha256,
            int stderrBytes,
            boolean truncated,
            boolean outputIncomplete,
            Instant finishedAt) {
        return finish(
                tenant,
                id,
                status,
                failureReason,
                exitCode,
                stdoutSha256,
                stdoutBytes,
                stderrSha256,
                stderrBytes,
                truncated,
                outputIncomplete,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                finishedAt);
    }

    @Override
    public boolean finish(
            TenantId tenant,
            UUID id,
            CommandRunStatus status,
            String failureReason,
            Integer exitCode,
            String stdoutSha256,
            int stdoutBytes,
            String stderrSha256,
            int stderrBytes,
            boolean truncated,
            boolean outputIncomplete,
            String policyId,
            String cwdRootId,
            String cwdRelative,
            List<String> envNames,
            String envSha256,
            String refusalCode,
            String refusalField,
            Instant finishedAt) {
        return jdbc.update(
                        FINISH,
                        status.name(),
                        failureReason,
                        exitCode,
                        stdoutSha256,
                        stdoutBytes,
                        stderrSha256,
                        stderrBytes,
                        truncated,
                        outputIncomplete,
                        policyId,
                        cwdRootId,
                        cwdRelative,
                        names(envNames),
                        envSha256,
                        refusalCode,
                        refusalField,
                        finishedAt.toEpochMilli(),
                        tenant.toString(),
                        id.toString())
                == 1;
    }

    @Override
    public int collect(TenantId tenant, Instant before) {
        return jdbc.update(COLLECT, tenant.toString(), before.toEpochMilli());
    }

    private CommandRun map(ResultSet row, int index) throws SQLException {
        String script = row.getString("script_id");
        return new CommandRun(
                UUID.fromString(row.getString("id")),
                TenantId.parse(row.getString("tenant_id")),
                AgentId.parse(row.getString("agent_id")),
                row.getString("actor"),
                row.getString("command_id"),
                script == null ? null : UUID.fromString(script),
                CommandRunStatus.valueOf(row.getString("status")),
                row.getString("failure_reason"),
                integer(row, "exit_code"),
                row.getString("stdout_sha256"),
                row.getInt("stdout_bytes"),
                row.getString("stderr_sha256"),
                row.getInt("stderr_bytes"),
                row.getBoolean("truncated"),
                row.getBoolean("output_incomplete"),
                Instant.ofEpochMilli(row.getLong("created_at_epoch_millis")),
                instant(row, "started_at_epoch_millis"),
                instant(row, "finished_at_epoch_millis"),
                row.getBoolean("environment_dropped"),
                row.getString("policy_id"),
                row.getString("cwd_root_id"),
                row.getString("cwd_relative"),
                names(row.getString("env_names")),
                row.getString("env_sha256"),
                row.getString("refusal_code"),
                row.getString("refusal_field"));
    }

    /** The environment is stored as its sorted names, joined on a comma: an env name cannot contain one. */
    private static String names(List<String> values) {
        return values == null || values.isEmpty() ? null : String.join(",", values);
    }

    private static List<String> names(String stored) {
        if (stored == null || stored.isBlank()) {
            return List.of();
        }
        return Arrays.stream(stored.split(","))
                .filter(part -> !part.isBlank())
                .sorted()
                .toList();
    }

    private static Long instant(Instant value) {
        return value == null ? null : value.toEpochMilli();
    }

    private static Instant instant(ResultSet row, String column) throws SQLException {
        long value = row.getLong(column);
        return row.wasNull() ? null : Instant.ofEpochMilli(value);
    }

    private static Integer integer(ResultSet row, String column) throws SQLException {
        int value = row.getInt(column);
        return row.wasNull() ? null : value;
    }
}
