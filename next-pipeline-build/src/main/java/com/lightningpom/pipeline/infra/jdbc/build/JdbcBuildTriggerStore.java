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
package com.lightningpom.pipeline.infra.jdbc.build;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.build.BuildTrigger;
import com.lightningpom.core.build.BuildTriggerStore;
import com.lightningpom.pipeline.core.build.BuildTriggerNameTakenException;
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

/**
 * The bearer-token doors into build configurations (P2#17).
 *
 * <p>{@link #claim} is the only interesting statement: it moves {@code last_used_at} in the WHERE clause, so the
 * minimum interval is decided by the engine rather than by a read followed by a write. Two control-plane
 * instances therefore cannot spend the same window; the loser's update matches no row and is answered as a
 * throttle. The interval travels as the row's own column, not as an argument, so a trigger created with a
 * different budget cannot be spent against another one's rule.
 */
public class JdbcBuildTriggerStore implements BuildTriggerStore {

    private static final String COLUMNS = "tenant_id, id, config_id, name, token_hash, token_prefix,"
            + " min_interval_seconds, expires_at_epoch_millis, revoked_at_epoch_millis,"
            + " last_used_at_epoch_millis, created_at_epoch_millis, created_by";

    private static final String INSERT =
            "INSERT INTO build_trigger (" + COLUMNS + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

    private static final String SELECT_BY_HASH = "SELECT " + COLUMNS + " FROM build_trigger WHERE token_hash = ?";

    private static final String SELECT_CONFIG =
            "SELECT " + COLUMNS + " FROM build_trigger WHERE tenant_id = ? AND config_id = ? ORDER BY name";

    private static final String REVOKE = "UPDATE build_trigger SET revoked_at_epoch_millis = ?"
            + " WHERE tenant_id = ? AND config_id = ? AND id = ? AND revoked_at_epoch_millis IS NULL";

    /** One statement decides revoked, expired and the row's own interval; see the class commentary. */
    private static final String CLAIM = "UPDATE build_trigger SET last_used_at_epoch_millis = ?"
            + " WHERE token_hash = ?"
            + " AND revoked_at_epoch_millis IS NULL"
            + " AND expires_at_epoch_millis > ?"
            + " AND (last_used_at_epoch_millis IS NULL OR last_used_at_epoch_millis + min_interval_seconds * 1000 <= ?)";

    private static final RowMapper<BuildTrigger> MAPPER = JdbcBuildTriggerStore::map;

    private final JdbcTemplate jdbc;

    public JdbcBuildTriggerStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void create(BuildTrigger trigger) {
        try {
            jdbc.update(
                    INSERT,
                    trigger.tenant().toString(),
                    trigger.id().toString(),
                    trigger.configId().toString(),
                    trigger.name(),
                    trigger.tokenHash(),
                    trigger.tokenPrefix(),
                    trigger.minIntervalSeconds(),
                    trigger.expiresAt().toEpochMilli(),
                    millis(trigger.revokedAt()),
                    millis(trigger.lastUsedAt()),
                    trigger.createdAt().toEpochMilli(),
                    trigger.createdBy());
        } catch (DataAccessException e) {
            if (ConstraintViolations.isUniqueViolation(e)) {
                throw new BuildTriggerNameTakenException(
                        "config " + trigger.configId() + " already has a trigger named " + trigger.name());
            }
            throw e;
        }
    }

    @Override
    public List<BuildTrigger> list(TenantId tenant, UUID configId) {
        return jdbc.query(SELECT_CONFIG, MAPPER, tenant.toString(), configId.toString());
    }

    @Override
    public Optional<BuildTrigger> findByTokenHash(String tokenHash) {
        return jdbc.query(SELECT_BY_HASH, MAPPER, tokenHash).stream().findFirst();
    }

    @Override
    public boolean revoke(TenantId tenant, UUID configId, UUID id, Instant revokedAt) {
        return jdbc.update(REVOKE, revokedAt.toEpochMilli(), tenant.toString(), configId.toString(), id.toString())
                == 1;
    }

    @Override
    public boolean claim(String tokenHash, Instant now) {
        long millis = now.toEpochMilli();
        return jdbc.update(CLAIM, millis, tokenHash, millis, millis) == 1;
    }

    private static Long millis(Instant instant) {
        return instant == null ? null : instant.toEpochMilli();
    }

    private static BuildTrigger map(ResultSet row, int index) throws SQLException {
        return new BuildTrigger(
                UUID.fromString(row.getString("id")),
                TenantId.parse(row.getString("tenant_id")),
                UUID.fromString(row.getString("config_id")),
                row.getString("name"),
                row.getString("token_hash"),
                row.getString("token_prefix"),
                row.getInt("min_interval_seconds"),
                Instant.ofEpochMilli(row.getLong("expires_at_epoch_millis")),
                instantOrNull(row, "revoked_at_epoch_millis"),
                instantOrNull(row, "last_used_at_epoch_millis"),
                Instant.ofEpochMilli(row.getLong("created_at_epoch_millis")),
                row.getString("created_by"));
    }

    private static Instant instantOrNull(ResultSet row, String column) throws SQLException {
        long value = row.getLong(column);
        return row.wasNull() ? null : Instant.ofEpochMilli(value);
    }
}
