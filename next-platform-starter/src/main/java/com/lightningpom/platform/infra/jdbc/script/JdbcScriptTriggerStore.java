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
package com.lightningpom.platform.infra.jdbc.script;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.script.ScriptTrigger;
import com.lightningpom.core.script.ScriptTriggerNameTakenException;
import com.lightningpom.core.script.ScriptTriggerStore;
import com.lightningpom.platform.infra.jdbc.ConstraintViolations;
import com.lightningpom.platform.infra.jdbc.PagedQuery;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * The public doors on both engines.
 *
 * <p>{@link #claim} is the only interesting statement: it moves {@code last_used_at} in the WHERE clause, so
 * the minimum interval is decided by the engine rather than by a read followed by a write. Two control-plane
 * instances therefore cannot spend the same window; the loser's update matches no row and is answered as a
 * throttle. The interval travels as the row's own column, not as an argument, so a trigger created with a
 * different budget cannot be spent against another one's rule.
 *
 * <p>The variables column is JSON for the same reason {@code command_batch.variables_json} is: it is a map of
 * strings an operator saved, and the row is read back whole.
 */
public class JdbcScriptTriggerStore implements ScriptTriggerStore {

    private static final String COLUMNS = "tenant_id, id, script_id, name, token_hash, token_prefix, agent_id,"
            + " variables_json, min_interval_seconds, expires_at_epoch_millis, revoked_at_epoch_millis,"
            + " last_used_at_epoch_millis, created_at_epoch_millis, created_by";

    private static final String INSERT =
            "INSERT INTO script_trigger (" + COLUMNS + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

    private static final String SELECT_BY_HASH = "SELECT " + COLUMNS + " FROM script_trigger WHERE token_hash = ?";

    private static final String SELECT_ONE =
            "SELECT " + COLUMNS + " FROM script_trigger WHERE tenant_id = ? AND script_id = ? AND id = ?";

    private static final String PAGE_PREDICATE = " FROM script_trigger WHERE tenant_id = ? AND script_id = ?";

    /**
     * Revocation is a conditional update for the same reason the claim is: the answer has to say whether this
     * call closed the door or found it closed, and a read-then-write would answer for a row that changed in
     * between.
     */
    private static final String REVOKE = "UPDATE script_trigger SET revoked_at_epoch_millis = ?"
            + " WHERE tenant_id = ? AND script_id = ? AND id = ? AND revoked_at_epoch_millis IS NULL";

    // Script deletion closes every door the script still has in one statement; the conditional revoked_at
    // keeps it from stamping a trigger twice, so the returned count is the number of doors it actually closed.
    private static final String REVOKE_ALL =
            "UPDATE script_trigger SET revoked_at_epoch_millis = ? WHERE tenant_id = ? AND script_id = ?"
                    + " AND revoked_at_epoch_millis IS NULL";

    /**
     * One statement decides all three refusals: revoked, expired, and the row's own minimum interval. The
     * interval is added to the stored timestamp rather than subtracted from the argument so every comparison
     * stays on the column's side of the operator.
     */
    private static final String CLAIM = "UPDATE script_trigger SET last_used_at_epoch_millis = ?"
            + " WHERE token_hash = ?"
            + " AND revoked_at_epoch_millis IS NULL"
            + " AND (expires_at_epoch_millis IS NULL OR expires_at_epoch_millis > ?)"
            + " AND (last_used_at_epoch_millis IS NULL OR last_used_at_epoch_millis + min_interval_seconds * 1000 <= ?)";

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static final RowMapper<ScriptTrigger> MAPPER = JdbcScriptTriggerStore::map;

    private final JdbcTemplate jdbc;

    public JdbcScriptTriggerStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void create(ScriptTrigger trigger) {
        try {
            jdbc.update(
                    INSERT,
                    trigger.tenant().toString(),
                    trigger.id().toString(),
                    trigger.scriptId().toString(),
                    trigger.name(),
                    trigger.tokenHash(),
                    trigger.tokenPrefix(),
                    trigger.agentId().toString(),
                    encode(trigger.variables()),
                    trigger.minIntervalSeconds(),
                    millis(trigger.expiresAt()),
                    millis(trigger.revokedAt()),
                    millis(trigger.lastUsedAt()),
                    trigger.createdAt().toEpochMilli(),
                    trigger.createdBy());
        } catch (DataAccessException e) {
            if (ConstraintViolations.isUniqueViolation(e)) {
                throw new ScriptTriggerNameTakenException(
                        "script " + trigger.scriptId() + " already has a trigger named " + trigger.name());
            }
            throw e;
        }
    }

    @Override
    public Optional<ScriptTrigger> findByTokenHash(String tokenHash) {
        return jdbc.query(SELECT_BY_HASH, MAPPER, tokenHash).stream().findFirst();
    }

    @Override
    public Optional<ScriptTrigger> find(TenantId tenant, UUID scriptId, UUID triggerId) {
        return jdbc.query(SELECT_ONE, MAPPER, tenant.toString(), scriptId.toString(), triggerId.toString()).stream()
                .findFirst();
    }

    @Override
    public PageResult<ScriptTrigger> page(TenantId tenant, UUID scriptId, PageRequest request) {
        List<Object> args = new ArrayList<>();
        args.add(tenant.toString());
        args.add(scriptId.toString());
        return PagedQuery.fetch(
                jdbc,
                "SELECT COUNT(*)" + PAGE_PREDICATE,
                "SELECT " + COLUMNS + PAGE_PREDICATE + " ORDER BY created_at_epoch_millis DESC, name LIMIT ? OFFSET ?",
                MAPPER,
                request,
                args);
    }

    @Override
    public boolean revoke(TenantId tenant, UUID scriptId, UUID triggerId, Instant at) {
        return jdbc.update(REVOKE, at.toEpochMilli(), tenant.toString(), scriptId.toString(), triggerId.toString()) > 0;
    }

    @Override
    public int revokeAllForScript(TenantId tenant, UUID scriptId, Instant at) {
        return jdbc.update(REVOKE_ALL, at.toEpochMilli(), tenant.toString(), scriptId.toString());
    }

    @Override
    public boolean claim(String tokenHash, Instant now) {
        long at = now.toEpochMilli();
        return jdbc.update(CLAIM, at, tokenHash, at, at) > 0;
    }

    private static Long millis(Instant value) {
        return value == null ? null : value.toEpochMilli();
    }

    private static String encode(Map<String, String> variables) {
        if (variables == null || variables.isEmpty()) {
            return null;
        }
        return JSON.writeValueAsString(new LinkedHashMap<>(variables));
    }

    /** A malformed stored row is a runtime failure of the door, not a request mistake: no caller wrote it. */
    private static Map<String, String> decode(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            return JSON.readValue(json, new TypeReference<LinkedHashMap<String, String>>() {});
        } catch (RuntimeException corrupted) {
            throw new IllegalStateException("stored trigger variables are malformed", corrupted);
        }
    }

    private static ScriptTrigger map(ResultSet rs, int row) throws SQLException {
        return new ScriptTrigger(
                UUID.fromString(rs.getString("id")),
                TenantId.parse(rs.getString("tenant_id")),
                UUID.fromString(rs.getString("script_id")),
                rs.getString("name"),
                rs.getString("token_hash"),
                rs.getString("token_prefix"),
                AgentId.parse(rs.getString("agent_id")),
                decode(rs.getString("variables_json")),
                rs.getInt("min_interval_seconds"),
                instant(rs, "expires_at_epoch_millis"),
                instant(rs, "revoked_at_epoch_millis"),
                instant(rs, "last_used_at_epoch_millis"),
                Instant.ofEpochMilli(rs.getLong("created_at_epoch_millis")),
                rs.getString("created_by"));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? null : Instant.ofEpochMilli(value);
    }
}
