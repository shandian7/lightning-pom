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

import com.lightningpom.asset.core.command.CommandBatch;
import com.lightningpom.asset.core.command.CommandBatchStaleRun;
import com.lightningpom.asset.core.command.CommandBatchStore;
import com.lightningpom.asset.core.command.CommandBatchTarget;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.ResolvedScope;
import com.lightningpom.platform.infra.jdbc.PagedQuery;
import com.lightningpom.platform.infra.jdbc.ScopeSql;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * The batch rows and their targets. The SQL that used to live in the application service and dispatcher lives
 * here behind the {@link CommandBatchStore} port; every value is bound, never spliced. The variables JSON is
 * encoded/decoded here so the core domain holds plain maps and stays free of any JSON library.
 *
 * <p>Every statement is a named constant so the tenant-scope scan reads the whole layer. The target statements
 * are keyed by {@code batch_id}: the batch row is resolved under the caller's tenant before any of them runs,
 * so the key is the scope. The dispatcher's claim/lease statements are fleet-wide queue scans, the same shape
 * as the alert lease and build cron scans. Both sets are named in {@code TenantScopeInventoryTest}.
 */
public class JdbcCommandBatchStore implements CommandBatchStore {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static final String BATCH_COLUMNS =
            "id, tenant_id, script_id, requested_by, target_count, concurrency, timeout_millis,"
                    + " cancel_requested, created_at_epoch_millis, variables_json, secret_refs_json,"
                    + " dispatch_owner, dispatch_lease_until";

    private static final String INSERT_BATCH =
            "INSERT INTO command_batch (id, tenant_id, script_id, requested_by, target_count, concurrency,"
                    + " timeout_millis, created_at_epoch_millis, variables_json, secret_refs_json)"
                    + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

    private static final String INSERT_TARGET =
            "INSERT INTO command_batch_target (batch_id, agent_id, run_id, error, created_at_epoch_millis)"
                    + " VALUES (?, ?, NULL, NULL, ?)";

    private static final String SELECT_BATCH = "SELECT " + BATCH_COLUMNS + " FROM command_batch";

    private static final String SELECT_BATCH_BY_ID = SELECT_BATCH + " WHERE tenant_id = ? AND id = ?";

    private static final String TARGET_COLUMNS = "batch_id, agent_id, run_id, error, created_at_epoch_millis";

    private static final String SELECT_TARGETS =
            "SELECT " + TARGET_COLUMNS + " FROM command_batch_target WHERE batch_id = ? ORDER BY agent_id";

    private static final String SELECT_TARGETS_FOR_BASE =
            "SELECT " + TARGET_COLUMNS + " FROM command_batch_target WHERE batch_id IN (";

    private static final String UPDATE_CANCEL = "UPDATE command_batch SET cancel_requested = TRUE"
            + " WHERE id = ? AND tenant_id = ? AND cancel_requested = FALSE";

    private static final String UPDATE_LINK =
            "UPDATE command_batch_target SET run_id = ? WHERE batch_id = ? AND agent_id = ?";

    private static final String UPDATE_FAIL =
            "UPDATE command_batch_target SET error = ? WHERE batch_id = ? AND agent_id = ?";

    private static final String SELECT_CLAIM_DUE =
            "SELECT " + BATCH_COLUMNS + " FROM command_batch b WHERE b.cancel_requested = 0"
                    + " AND (b.dispatch_lease_until IS NULL OR b.dispatch_lease_until < ?)"
                    + " AND EXISTS (SELECT 1 FROM command_batch_target t"
                    + " WHERE t.batch_id = b.id AND t.run_id IS NULL AND t.error IS NULL)"
                    + " ORDER BY b.created_at_epoch_millis LIMIT ?";

    private static final String UPDATE_CLAIM = "UPDATE command_batch SET dispatch_owner = ?, dispatch_lease_until = ?"
            + " WHERE id = ? AND (dispatch_lease_until IS NULL OR dispatch_lease_until < ?)";

    private static final String UPDATE_RENEW_LEASE =
            "UPDATE command_batch SET dispatch_lease_until = ? WHERE id = ? AND dispatch_owner = ?";

    private static final String SELECT_ACTIVE_COUNT =
            "SELECT COUNT(*) FROM command_batch_target t JOIN command_run r ON r.id = t.run_id"
                    + " WHERE t.batch_id = ? AND r.status IN ('QUEUED', 'RUNNING')";

    private static final String SELECT_PENDING =
            "SELECT agent_id FROM command_batch_target WHERE batch_id = ? AND run_id IS NULL"
                    + " AND error IS NULL ORDER BY created_at_epoch_millis, agent_id LIMIT ?";

    private static final String DELETE_SWEEP_TARGETS = "DELETE FROM command_batch_target WHERE batch_id IN"
            + " (SELECT id FROM command_batch WHERE tenant_id = ? AND created_at_epoch_millis < ?)";

    private static final String DELETE_SWEEP_BATCH =
            "DELETE FROM command_batch WHERE tenant_id = ? AND created_at_epoch_millis < ?";

    private static final String SELECT_STALE_QUEUED = "SELECT b.tenant_id, t.batch_id, t.agent_id, t.run_id"
            + " FROM command_batch_target t JOIN command_run r ON r.id = t.run_id"
            + " JOIN command_batch b ON b.id = t.batch_id"
            + " WHERE t.run_id IS NOT NULL AND r.status = 'QUEUED' AND r.created_at_epoch_millis < ?";

    private final JdbcTemplate jdbc;

    public JdbcCommandBatchStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public CommandBatch create(CommandBatch batch, List<CommandBatchTarget> targets) {
        jdbc.update(
                INSERT_BATCH,
                batch.id().toString(),
                batch.tenant().toString(),
                batch.scriptId().toString(),
                batch.requestedBy(),
                batch.targetCount(),
                batch.concurrency(),
                batch.timeoutMillis(),
                batch.createdAt().toEpochMilli(),
                encode(batch.variables()),
                encode(batch.secretRefs()));
        for (CommandBatchTarget target : targets) {
            jdbc.update(
                    INSERT_TARGET,
                    target.batchId().toString(),
                    target.agent().value().toString(),
                    target.createdAt().toEpochMilli());
        }
        return batch;
    }

    @Override
    public Optional<CommandBatch> find(TenantId tenant, UUID id) {
        return jdbc.query(SELECT_BATCH_BY_ID, this::mapBatch, tenant.toString(), id.toString()).stream()
                .findFirst();
    }

    @Override
    public PageResult<CommandBatch> page(TenantId tenant, ResolvedScope scope, String callerId, PageRequest request) {
        // A batch's row scope is the script it dispatched: SCRIPT CUSTOM ids are script ids, so the id column
        // is script_id. The owner column is not used - the read scopes by script, not by who requested it.
        ScopeSql scoped = ScopeSql.of(scope, callerId, "script_id", null);
        String predicate = " WHERE tenant_id = ? AND " + scoped.sql();
        List<Object> args = new ArrayList<>();
        args.add(tenant.toString());
        args.addAll(scoped.args());
        return PagedQuery.fetch(
                jdbc,
                "SELECT COUNT(*) FROM command_batch" + predicate,
                SELECT_BATCH + predicate + " ORDER BY created_at_epoch_millis DESC LIMIT ? OFFSET ?",
                this::mapBatch,
                request,
                args);
    }

    @Override
    public List<CommandBatchTarget> targets(UUID batchId) {
        return jdbc.query(SELECT_TARGETS, this::mapTarget, batchId.toString());
    }

    @Override
    public List<CommandBatchTarget> targetsFor(Collection<UUID> batchIds) {
        if (batchIds.isEmpty()) {
            return List.of();
        }
        String sql = SELECT_TARGETS_FOR_BASE
                + String.join(", ", Collections.nCopies(batchIds.size(), "?"))
                + ") ORDER BY batch_id, agent_id";
        List<Object> args = new ArrayList<>();
        for (UUID id : batchIds) {
            args.add(id.toString());
        }
        return jdbc.query(sql, this::mapTarget, args.toArray());
    }

    @Override
    public boolean requestCancel(TenantId tenant, UUID id) {
        return jdbc.update(UPDATE_CANCEL, id.toString(), tenant.toString()) == 1;
    }

    @Override
    public void linkTarget(UUID batchId, AgentId agent, UUID runId) {
        jdbc.update(
                UPDATE_LINK, runId.toString(), batchId.toString(), agent.value().toString());
    }

    @Override
    public void failTarget(UUID batchId, AgentId agent, String error) {
        jdbc.update(
                UPDATE_FAIL,
                CommandBatchTarget.boundedError(error),
                batchId.toString(),
                agent.value().toString());
    }

    @Override
    public List<CommandBatch> claimDue(Instant now, int limit) {
        return jdbc.query(SELECT_CLAIM_DUE, this::mapBatch, now.toEpochMilli(), limit);
    }

    @Override
    public boolean claim(UUID batchId, String owner, Instant until) {
        return jdbc.update(UPDATE_CLAIM, owner, until.toEpochMilli(), batchId.toString(), until.toEpochMilli()) == 1;
    }

    @Override
    public void renewLease(UUID batchId, String owner, Instant until) {
        jdbc.update(UPDATE_RENEW_LEASE, until.toEpochMilli(), batchId.toString(), owner);
    }

    @Override
    public int activeCount(UUID batchId) {
        Integer count = jdbc.queryForObject(SELECT_ACTIVE_COUNT, Integer.class, batchId.toString());
        return count == null ? 0 : count;
    }

    @Override
    public List<AgentId> pendingTargets(UUID batchId, int limit) {
        return jdbc.queryForList(SELECT_PENDING, String.class, batchId.toString(), limit).stream()
                .map(AgentId::parse)
                .toList();
    }

    @Override
    public int sweep(TenantId tenant, Instant cutoff) {
        // Targets go by explicit delete rather than FK cascade, which SQLite only enforces with foreign_keys on.
        jdbc.update(DELETE_SWEEP_TARGETS, tenant.toString(), cutoff.toEpochMilli());
        return jdbc.update(DELETE_SWEEP_BATCH, tenant.toString(), cutoff.toEpochMilli());
    }

    @Override
    public List<CommandBatchStaleRun> staleQueued(Instant cutoff) {
        return jdbc.query(
                SELECT_STALE_QUEUED,
                (row, index) -> new CommandBatchStaleRun(
                        TenantId.parse(row.getString("tenant_id")),
                        UUID.fromString(row.getString("batch_id")),
                        AgentId.parse(row.getString("agent_id")),
                        UUID.fromString(row.getString("run_id"))),
                cutoff.toEpochMilli());
    }

    private CommandBatch mapBatch(ResultSet row, int index) throws SQLException {
        String owner = row.getString("dispatch_owner");
        long lease = row.getLong("dispatch_lease_until");
        Instant leaseUntil = row.wasNull() ? null : Instant.ofEpochMilli(lease);
        return new CommandBatch(
                UUID.fromString(row.getString("id")),
                TenantId.parse(row.getString("tenant_id")),
                UUID.fromString(row.getString("script_id")),
                row.getString("requested_by"),
                row.getInt("target_count"),
                row.getInt("concurrency"),
                row.getLong("timeout_millis"),
                row.getBoolean("cancel_requested"),
                Instant.ofEpochMilli(row.getLong("created_at_epoch_millis")),
                decode(row.getString("variables_json")),
                decode(row.getString("secret_refs_json")),
                owner,
                leaseUntil);
    }

    private CommandBatchTarget mapTarget(ResultSet row, int index) throws SQLException {
        String runId = row.getString("run_id");
        return new CommandBatchTarget(
                UUID.fromString(row.getString("batch_id")),
                AgentId.parse(row.getString("agent_id")),
                runId == null ? null : UUID.fromString(runId),
                row.getString("error"),
                Instant.ofEpochMilli(row.getLong("created_at_epoch_millis")));
    }

    private static String encode(Map<String, String> values) {
        if (values == null || values.isEmpty()) {
            return null;
        }
        return JSON.writeValueAsString(new LinkedHashMap<>(values));
    }

    private static Map<String, String> decode(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        return JSON.readValue(json, new TypeReference<LinkedHashMap<String, String>>() {});
    }
}
