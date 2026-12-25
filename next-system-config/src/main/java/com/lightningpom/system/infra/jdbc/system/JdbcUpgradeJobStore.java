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
package com.lightningpom.system.infra.jdbc.system;

import com.lightningpom.core.system.UpgradeJobStore;
import com.lightningpom.core.system.UpgradeStage;
import com.lightningpom.core.system.UpgradeTarget;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

/** The upgrade job shell (P2). A platform job has no tenant; an agent job is scoped by its tenant. */
public class JdbcUpgradeJobStore implements UpgradeJobStore {

    private static final String COLUMNS = "id, target, tenant_id, agent_id, from_version, to_version, stage,"
            + " percent, detail, package_name, package_sha256, created_by, created_at_epoch_millis,"
            + " updated_at_epoch_millis";

    private static final String SELECT = "SELECT " + COLUMNS + " FROM upgrade_job";

    /** The fleet sweep reads every job of a target; a tenant read narrows it in the engine. */
    private static final String BY_TARGET = SELECT + " WHERE target = ? ORDER BY updated_at_epoch_millis DESC LIMIT ?";

    private static final String BY_TARGET_TENANT =
            SELECT + " WHERE target = ? AND tenant_id = ? ORDER BY updated_at_epoch_millis DESC LIMIT ?";

    private static final String INSERT =
            "INSERT INTO upgrade_job (" + COLUMNS + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

    /** Progress is rewritten on the same id, so a repeated {@code record} is an update rather than a second row. */
    private static final String UPDATE =
            "UPDATE upgrade_job SET target = ?, tenant_id = ?, agent_id = ?, from_version = ?, to_version = ?,"
                    + " stage = ?, percent = ?, detail = ?, package_name = ?, package_sha256 = ?, created_by = ?,"
                    + " created_at_epoch_millis = ?, updated_at_epoch_millis = ? WHERE id = ?";

    private static final RowMapper<UpgradeJob> MAPPER = (rs, row) -> read(rs);

    private final JdbcTemplate jdbc;

    public JdbcUpgradeJobStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public UpgradeJob find(UUID id) {
        List<UpgradeJob> found = jdbc.query(SELECT + " WHERE id = ?", MAPPER, id.toString());
        return found.isEmpty() ? null : found.getFirst();
    }

    @Override
    public List<UpgradeJob> list(String target, String tenantId, int limit) {
        // A null tenant means "no tenant filter" - that is how a platform administrator sweeps the fleet.
        // Platform jobs are the ones that actually have a NULL tenant, so filtering on the column would
        // silently hide every machine job from the sweep.
        String sql = BY_TARGET;
        if (tenantId == null) {
            return jdbc.query(sql, MAPPER, target, limit);
        }
        return jdbc.query(BY_TARGET_TENANT, MAPPER, target, tenantId, limit);
    }

    @Override
    public synchronized void record(UpgradeJob job) {
        if (find(job.id()) == null) {
            jdbc.update(
                    INSERT,
                    job.id().toString(),
                    job.target().name(),
                    job.tenantId(),
                    job.agentId(),
                    job.fromVersion(),
                    job.toVersion(),
                    job.stage().name(),
                    job.percent(),
                    job.detail(),
                    job.packageName(),
                    job.packageSha256(),
                    job.createdBy(),
                    job.createdAt().toEpochMilli(),
                    job.updatedAt().toEpochMilli());
            return;
        }
        jdbc.update(
                UPDATE,
                job.target().name(),
                job.tenantId(),
                job.agentId(),
                job.fromVersion(),
                job.toVersion(),
                job.stage().name(),
                job.percent(),
                job.detail(),
                job.packageName(),
                job.packageSha256(),
                job.createdBy(),
                job.createdAt().toEpochMilli(),
                job.updatedAt().toEpochMilli(),
                job.id().toString());
    }

    private static UpgradeJob read(ResultSet rs) throws SQLException {
        String tenant = rs.getString("tenant_id");
        String agent = rs.getString("agent_id");
        return new UpgradeJob(
                UUID.fromString(rs.getString("id")),
                UpgradeTarget.valueOf(rs.getString("target")),
                tenant == null || tenant.isBlank() ? null : tenant,
                agent == null || agent.isBlank() ? null : agent,
                rs.getString("from_version"),
                rs.getString("to_version"),
                UpgradeStage.valueOf(rs.getString("stage")),
                rs.getInt("percent"),
                rs.getString("detail"),
                rs.getString("package_name"),
                rs.getString("package_sha256"),
                rs.getString("created_by"),
                Instant.ofEpochMilli(rs.getLong("created_at_epoch_millis")),
                Instant.ofEpochMilli(rs.getLong("updated_at_epoch_millis")));
    }
}
