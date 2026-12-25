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

import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.pipeline.core.pipeline.PipelineTrigger;
import com.lightningpom.pipeline.core.pipeline.PipelineTriggerKind;
import com.lightningpom.pipeline.core.pipeline.PipelineTriggerStore;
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

/** JDBC leases, idempotency and replay storage for pipeline triggers. */
public class JdbcPipelineTriggerStore implements PipelineTriggerStore {

    private static final String COLUMNS =
            "tenant_id, id, definition_id, kind, cron_expression, timezone, secret_ciphertext, secret_key_version,"
                    + " enabled, next_fire_at_epoch_millis, last_fired_at_epoch_millis, last_missed_at_epoch_millis,"
                    + " min_interval_seconds, claim_token, claim_expires_at_epoch_millis, created_at_epoch_millis,"
                    + " updated_at_epoch_millis";
    private static final String SELECT_HOOK =
            "SELECT " + COLUMNS + " FROM pipeline_trigger WHERE id = ? AND kind = 'HOOK'";
    private static final String SELECT_BY_ID =
            "SELECT " + COLUMNS + " FROM pipeline_trigger WHERE tenant_id = ? AND id = ?";
    private static final String SELECT_BY_DEFINITION =
            "SELECT " + COLUMNS + " FROM pipeline_trigger WHERE tenant_id = ? AND definition_id = ? ORDER BY kind";
    private static final String UPDATE_CRON =
            "UPDATE pipeline_trigger SET cron_expression = ?, timezone = ?, enabled = ?,"
                    + " min_interval_seconds = ?, next_fire_at_epoch_millis = ?, claim_token = NULL,"
                    + " claim_expires_at_epoch_millis = NULL, updated_at_epoch_millis = ?"
                    + " WHERE tenant_id = ? AND definition_id = ? AND kind = 'CRON'";
    private static final String INSERT_CRON =
            "INSERT INTO pipeline_trigger (tenant_id, id, definition_id, kind, cron_expression, timezone,"
                    + " enabled, next_fire_at_epoch_millis, min_interval_seconds, created_at_epoch_millis,"
                    + " updated_at_epoch_millis) VALUES (?, ?, ?, 'CRON', ?, ?, ?, ?, ?, ?, ?)";
    private static final String UPDATE_HOOK_SECRET =
            "UPDATE pipeline_trigger SET enabled = ?, min_interval_seconds = ?, secret_ciphertext = ?,"
                    + " secret_key_version = ?, updated_at_epoch_millis = ? WHERE tenant_id = ?"
                    + " AND definition_id = ? AND kind = 'HOOK'";
    private static final String UPDATE_HOOK =
            "UPDATE pipeline_trigger SET enabled = ?, min_interval_seconds = ?, updated_at_epoch_millis = ?"
                    + " WHERE tenant_id = ? AND definition_id = ? AND kind = 'HOOK'";
    private static final String INSERT_HOOK =
            "INSERT INTO pipeline_trigger (tenant_id, id, definition_id, kind, secret_ciphertext,"
                    + " secret_key_version, enabled, min_interval_seconds, created_at_epoch_millis,"
                    + " updated_at_epoch_millis) VALUES (?, ?, ?, 'HOOK', ?, ?, ?, ?, ?, ?)";
    private static final String ROTATE_HOOK_SECRET =
            "UPDATE pipeline_trigger SET secret_ciphertext = ?, secret_key_version = ?,"
                    + " updated_at_epoch_millis = ? WHERE tenant_id = ? AND id = ? AND kind = 'HOOK'";
    private static final String DELETE_TRIGGER =
            "DELETE FROM pipeline_trigger WHERE tenant_id = ? AND definition_id = ? AND kind = ?";
    private static final String UPDATE_CRON_BY_ID =
            "UPDATE pipeline_trigger SET cron_expression = ?, timezone = ?, enabled = ?,"
                    + " next_fire_at_epoch_millis = ?, claim_token = NULL, claim_expires_at_epoch_millis = NULL,"
                    + " updated_at_epoch_millis = ? WHERE tenant_id = ? AND id = ? AND kind = 'CRON'"
                    + " AND updated_at_epoch_millis = ?";
    private static final String UPDATE_HOOK_BY_ID =
            "UPDATE pipeline_trigger SET enabled = ?, updated_at_epoch_millis = ?"
                    + " WHERE tenant_id = ? AND id = ? AND kind = 'HOOK' AND updated_at_epoch_millis = ?";
    private static final String DELETE_BY_ID = "DELETE FROM pipeline_trigger WHERE tenant_id = ? AND id = ?";
    private static final String SELECT_DUE_CRON =
            "SELECT " + COLUMNS + " FROM pipeline_trigger WHERE enabled = TRUE AND kind = 'CRON'"
                    + " AND next_fire_at_epoch_millis <= ?"
                    + " AND (claim_expires_at_epoch_millis IS NULL OR claim_expires_at_epoch_millis <= ?)"
                    + " ORDER BY next_fire_at_epoch_millis LIMIT ?";
    private static final String CLAIM_CRON =
            "UPDATE pipeline_trigger SET claim_token = ?, claim_expires_at_epoch_millis = ?,"
                    + " updated_at_epoch_millis = ? WHERE tenant_id = ? AND id = ? AND kind = 'CRON'"
                    + " AND enabled = TRUE AND next_fire_at_epoch_millis = ?"
                    + " AND (claim_expires_at_epoch_millis IS NULL OR claim_expires_at_epoch_millis <= ?)";
    private static final String COMPLETE_CRON =
            "UPDATE pipeline_trigger SET next_fire_at_epoch_millis = ?, last_fired_at_epoch_millis = ?,"
                    + " last_missed_at_epoch_millis = ?, claim_token = NULL,"
                    + " claim_expires_at_epoch_millis = NULL, updated_at_epoch_millis = ?"
                    + " WHERE tenant_id = ? AND id = ? AND kind = 'CRON'"
                    + " AND next_fire_at_epoch_millis = ? AND claim_token = ?";
    private static final String CLAIM_HOOK =
            "UPDATE pipeline_trigger SET last_fired_at_epoch_millis = ?, updated_at_epoch_millis = ?"
                    + " WHERE tenant_id = ? AND id = ? AND kind = 'HOOK' AND enabled = TRUE"
                    + " AND (last_fired_at_epoch_millis IS NULL OR last_fired_at_epoch_millis <= ?)";
    private static final String INSERT_REQUEST =
            "INSERT INTO pipeline_trigger_request (tenant_id, trigger_id, idempotency_key,"
                    + " timestamp_epoch_millis, body_sha256, created_at_epoch_millis) VALUES (?, ?, ?, ?, ?, ?)";
    private static final String DELETE_REQUEST =
            "DELETE FROM pipeline_trigger_request WHERE tenant_id = ? AND trigger_id = ? AND idempotency_key = ?";
    private static final String CLEANUP_REQUESTS =
            "DELETE FROM pipeline_trigger_request WHERE created_at_epoch_millis < ?";
    private static final RowMapper<PipelineTrigger> MAPPER = (row, index) -> map(row);

    private final JdbcTemplate jdbc;

    public JdbcPipelineTriggerStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<PipelineTrigger> findHook(UUID hookId) {
        return jdbc.query(SELECT_HOOK, MAPPER, hookId.toString()).stream().findFirst();
    }

    @Override
    public List<PipelineTrigger> triggers(UUID tenantId, UUID definitionId) {
        return jdbc.query(SELECT_BY_DEFINITION, MAPPER, tenantId.toString(), definitionId.toString());
    }

    @Override
    public Optional<PipelineTrigger> find(UUID tenantId, UUID triggerId) {
        return jdbc.query(SELECT_BY_ID, MAPPER, tenantId.toString(), triggerId.toString()).stream()
                .findFirst();
    }

    @Override
    public boolean updateCron(
            UUID tenantId,
            UUID triggerId,
            String cronExpression,
            String timezone,
            boolean enabled,
            Instant nextFireAt,
            Instant expectedUpdatedAt,
            Instant now) {
        return jdbc.update(
                        UPDATE_CRON_BY_ID,
                        cronExpression,
                        timezone,
                        enabled,
                        nextFireAt.toEpochMilli(),
                        now.toEpochMilli(),
                        tenantId.toString(),
                        triggerId.toString(),
                        expectedUpdatedAt.toEpochMilli())
                == 1;
    }

    @Override
    public boolean updateHookEnabled(
            UUID tenantId, UUID triggerId, boolean enabled, Instant expectedUpdatedAt, Instant now) {
        return jdbc.update(
                        UPDATE_HOOK_BY_ID,
                        enabled,
                        now.toEpochMilli(),
                        tenantId.toString(),
                        triggerId.toString(),
                        expectedUpdatedAt.toEpochMilli())
                == 1;
    }

    @Override
    public boolean deleteById(UUID tenantId, UUID triggerId) {
        return jdbc.update(DELETE_BY_ID, tenantId.toString(), triggerId.toString()) == 1;
    }

    @Override
    public void upsertCron(
            UUID tenantId,
            UUID definitionId,
            String cronExpression,
            String timezone,
            boolean enabled,
            int minIntervalSeconds,
            Instant nextFireAt,
            Instant now) {
        int changed = jdbc.update(
                UPDATE_CRON,
                cronExpression,
                timezone,
                enabled,
                minIntervalSeconds,
                nextFireAt.toEpochMilli(),
                now.toEpochMilli(),
                tenantId.toString(),
                definitionId.toString());
        if (changed > 0) {
            return;
        }
        jdbc.update(
                INSERT_CRON,
                tenantId.toString(),
                UUID.randomUUID().toString(),
                definitionId.toString(),
                cronExpression,
                timezone,
                enabled,
                nextFireAt.toEpochMilli(),
                minIntervalSeconds,
                now.toEpochMilli(),
                now.toEpochMilli());
    }

    @Override
    public void upsertHook(
            UUID tenantId,
            UUID definitionId,
            boolean enabled,
            int minIntervalSeconds,
            SealedSecret secret,
            Instant now) {
        boolean withSecret = secret != null;
        String sql = withSecret ? UPDATE_HOOK_SECRET : UPDATE_HOOK;
        Object[] args = withSecret
                ? new Object[] {
                    enabled,
                    minIntervalSeconds,
                    secret.ciphertext(),
                    secret.keyVersion(),
                    now.toEpochMilli(),
                    tenantId.toString(),
                    definitionId.toString()
                }
                : new Object[] {
                    enabled, minIntervalSeconds, now.toEpochMilli(), tenantId.toString(), definitionId.toString()
                };
        if (jdbc.update(sql, args) > 0) {
            return;
        }
        if (!withSecret) {
            throw new IllegalStateException("a new pipeline hook requires a secret");
        }
        jdbc.update(
                INSERT_HOOK,
                tenantId.toString(),
                UUID.randomUUID().toString(),
                definitionId.toString(),
                secret.ciphertext(),
                secret.keyVersion(),
                enabled,
                minIntervalSeconds,
                now.toEpochMilli(),
                now.toEpochMilli());
    }

    @Override
    public boolean rotateHookSecret(UUID tenantId, UUID triggerId, SealedSecret secret, Instant now) {
        return jdbc.update(
                        ROTATE_HOOK_SECRET,
                        secret.ciphertext(),
                        secret.keyVersion(),
                        now.toEpochMilli(),
                        tenantId.toString(),
                        triggerId.toString())
                == 1;
    }

    @Override
    public boolean delete(UUID tenantId, UUID definitionId, PipelineTriggerKind kind) {
        return jdbc.update(DELETE_TRIGGER, tenantId.toString(), definitionId.toString(), kind.name()) == 1;
    }

    @Override
    public List<PipelineTrigger> dueCron(Instant now, int limit) {
        return jdbc.query(SELECT_DUE_CRON, MAPPER, now.toEpochMilli(), now.toEpochMilli(), limit);
    }

    @Override
    public boolean claimCron(
            UUID tenantId, UUID triggerId, Instant expectedFireAt, Instant now, Instant leaseUntil, String claimToken) {
        return jdbc.update(
                        CLAIM_CRON,
                        claimToken,
                        leaseUntil.toEpochMilli(),
                        now.toEpochMilli(),
                        tenantId.toString(),
                        triggerId.toString(),
                        expectedFireAt.toEpochMilli(),
                        now.toEpochMilli())
                == 1;
    }

    @Override
    public boolean completeCron(
            UUID tenantId,
            UUID triggerId,
            Instant expectedFireAt,
            String claimToken,
            Instant nextFireAt,
            Instant lastFiredAt,
            Instant lastMissedAt,
            Instant now) {
        return jdbc.update(
                        COMPLETE_CRON,
                        nextFireAt.toEpochMilli(),
                        instant(lastFiredAt),
                        instant(lastMissedAt),
                        now.toEpochMilli(),
                        tenantId.toString(),
                        triggerId.toString(),
                        expectedFireAt.toEpochMilli(),
                        claimToken)
                == 1;
    }

    @Override
    public boolean claimHook(UUID tenantId, UUID triggerId, Instant now, int minIntervalSeconds) {
        long earliest = now.minusSeconds(minIntervalSeconds).toEpochMilli();
        return jdbc.update(
                        CLAIM_HOOK,
                        now.toEpochMilli(),
                        now.toEpochMilli(),
                        tenantId.toString(),
                        triggerId.toString(),
                        earliest)
                == 1;
    }

    @Override
    public boolean reserveHookRequest(
            UUID tenantId,
            UUID triggerId,
            String idempotencyKey,
            long timestampSeconds,
            String bodySha256,
            Instant now) {
        try {
            jdbc.update(
                    INSERT_REQUEST,
                    tenantId.toString(),
                    triggerId.toString(),
                    idempotencyKey,
                    timestampSeconds * 1000,
                    bodySha256,
                    now.toEpochMilli());
            return true;
        } catch (DataAccessException duplicate) {
            if (ConstraintViolations.isUniqueViolation(duplicate)) {
                return false;
            }
            throw duplicate;
        }
    }

    @Override
    public void releaseHookRequest(UUID tenantId, UUID triggerId, String idempotencyKey) {
        jdbc.update(DELETE_REQUEST, tenantId.toString(), triggerId.toString(), idempotencyKey);
    }

    @Override
    public int cleanupHookRequests(Instant before) {
        return jdbc.update(CLEANUP_REQUESTS, before.toEpochMilli());
    }

    private static PipelineTrigger map(ResultSet row) throws SQLException {
        PipelineTriggerKind kind = PipelineTriggerKind.valueOf(row.getString("kind"));
        SealedSecret secret = kind == PipelineTriggerKind.HOOK
                ? new SealedSecret(row.getString("secret_ciphertext"), row.getInt("secret_key_version"))
                : null;
        return new PipelineTrigger(
                UUID.fromString(row.getString("id")),
                UUID.fromString(row.getString("tenant_id")),
                UUID.fromString(row.getString("definition_id")),
                kind,
                row.getString("cron_expression"),
                row.getString("timezone"),
                secret,
                row.getBoolean("enabled"),
                instant(row, "next_fire_at_epoch_millis"),
                instant(row, "last_fired_at_epoch_millis"),
                instant(row, "last_missed_at_epoch_millis"),
                row.getInt("min_interval_seconds"),
                row.getString("claim_token"),
                instant(row, "claim_expires_at_epoch_millis"),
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
