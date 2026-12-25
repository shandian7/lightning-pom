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
import com.lightningpom.core.build.BuildScheduleStore;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

/** The schedule lease table. Every statement is tenant-scoped; the claim is one conditional UPDATE. */
public class JdbcBuildScheduleStore implements BuildScheduleStore {

    private static final String INSERT =
            "INSERT INTO build_schedule (tenant_id, config_id, next_fire_at_epoch_millis) VALUES (?, ?, ?)";

    private static final String UPDATE_NEXT =
            "UPDATE build_schedule SET next_fire_at_epoch_millis = ?, lease_owner = NULL,"
                    + " leased_until_epoch_millis = NULL WHERE tenant_id = ? AND config_id = ?";

    private static final String DELETE = "DELETE FROM build_schedule WHERE tenant_id = ? AND config_id = ?";

    private static final String SELECT_DUE =
            "SELECT tenant_id, config_id, next_fire_at_epoch_millis FROM build_schedule"
                    + " WHERE next_fire_at_epoch_millis <= ?"
                    + " AND (lease_owner IS NULL OR leased_until_epoch_millis <= ?)"
                    + " ORDER BY next_fire_at_epoch_millis LIMIT ?";

    private static final String CLAIM = "UPDATE build_schedule SET lease_owner = ?, leased_until_epoch_millis = ?"
            + " WHERE tenant_id = ? AND config_id = ? AND next_fire_at_epoch_millis <= ?"
            + " AND (lease_owner IS NULL OR leased_until_epoch_millis <= ?)";

    private static final RowMapper<DueSchedule> MAPPER = (rs, _) -> new DueSchedule(
            TenantId.parse(rs.getString("tenant_id")),
            UUID.fromString(rs.getString("config_id")),
            Instant.ofEpochMilli(rs.getLong("next_fire_at_epoch_millis")));

    private final JdbcTemplate jdbc;

    public JdbcBuildScheduleStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void upsert(TenantId tenant, UUID configId, String cron, Instant nextFireAt) {
        if (cron == null || cron.isBlank()) {
            delete(tenant, configId);
            return;
        }
        if (jdbc.update(UPDATE_NEXT, nextFireAt.toEpochMilli(), tenant.toString(), configId.toString()) > 0) {
            return;
        }
        try {
            jdbc.update(INSERT, tenant.toString(), configId.toString(), nextFireAt.toEpochMilli());
        } catch (DuplicateKeyException _) {
            jdbc.update(UPDATE_NEXT, nextFireAt.toEpochMilli(), tenant.toString(), configId.toString());
        }
    }

    @Override
    public void delete(TenantId tenant, UUID configId) {
        jdbc.update(DELETE, tenant.toString(), configId.toString());
    }

    @Override
    public List<DueSchedule> due(Instant now, int limit) {
        return jdbc.query(SELECT_DUE, MAPPER, now.toEpochMilli(), now.toEpochMilli(), limit);
    }

    @Override
    public boolean claim(TenantId tenant, UUID configId, Instant now, Instant leaseUntil, String owner) {
        return jdbc.update(
                        CLAIM,
                        owner,
                        leaseUntil.toEpochMilli(),
                        tenant.toString(),
                        configId.toString(),
                        now.toEpochMilli(),
                        now.toEpochMilli())
                > 0;
    }

    @Override
    public void advance(TenantId tenant, UUID configId, Instant nextFireAt) {
        jdbc.update(UPDATE_NEXT, nextFireAt.toEpochMilli(), tenant.toString(), configId.toString());
    }
}
