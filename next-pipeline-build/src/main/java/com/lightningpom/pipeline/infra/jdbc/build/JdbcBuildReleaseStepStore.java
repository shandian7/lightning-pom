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
import com.lightningpom.core.build.BuildReleaseStepKind;
import com.lightningpom.core.build.BuildReleaseStepStatus;
import com.lightningpom.pipeline.core.build.BuildReleaseStep;
import com.lightningpom.pipeline.core.build.BuildReleaseStepStore;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

/**
 * The release step log. The engine assigns {@code seq}; this adapter never invents a cursor.
 *
 * <p>Reads are scoped by tenant and batch in the query itself, so a caller that assembled a batch id from
 * another tenant gets an empty list rather than another tenant's lines. The optional target filter is the
 * same scope one level down.
 */
public class JdbcBuildReleaseStepStore implements BuildReleaseStepStore {

    private static final String INSERT = "INSERT INTO build_release_step"
            + " (tenant_id, batch_id, target_id, step, status, detail, occurred_at_epoch_millis)"
            + " VALUES (?, ?, ?, ?, ?, ?, ?)";

    private static final String COLUMNS =
            "seq, tenant_id, batch_id, target_id, step, status, detail, occurred_at_epoch_millis";

    private static final String SELECT_BATCH = "SELECT " + COLUMNS
            + " FROM build_release_step WHERE tenant_id = ? AND batch_id = ? AND seq > ?"
            + " ORDER BY seq LIMIT ?";

    private static final String SELECT_TARGET = "SELECT " + COLUMNS
            + " FROM build_release_step WHERE tenant_id = ? AND batch_id = ? AND target_id = ? AND seq > ?"
            + " ORDER BY seq LIMIT ?";

    private final JdbcTemplate jdbc;

    public JdbcBuildReleaseStepStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void append(
            TenantId tenant,
            UUID batchId,
            UUID targetId,
            BuildReleaseStepKind kind,
            BuildReleaseStepStatus status,
            String detail,
            Instant occurredAt) {
        jdbc.update(
                INSERT,
                tenant.toString(),
                batchId.toString(),
                targetId == null ? null : targetId.toString(),
                kind.name(),
                status.name(),
                detail,
                occurredAt.toEpochMilli());
    }

    @Override
    public List<BuildReleaseStep> read(TenantId tenant, UUID batchId, UUID targetId, long afterSequence, int limit) {
        if (targetId == null) {
            return jdbc.query(SELECT_BATCH, MAPPER, tenant.toString(), batchId.toString(), afterSequence, limit);
        }
        return jdbc.query(
                SELECT_TARGET,
                MAPPER,
                tenant.toString(),
                batchId.toString(),
                targetId.toString(),
                afterSequence,
                limit);
    }

    private static final RowMapper<BuildReleaseStep> MAPPER = JdbcBuildReleaseStepStore::map;

    private static BuildReleaseStep map(ResultSet row, int index) throws SQLException {
        return new BuildReleaseStep(
                row.getLong("seq"),
                TenantId.parse(row.getString("tenant_id")),
                UUID.fromString(row.getString("batch_id")),
                uuid(row, "target_id"),
                BuildReleaseStepKind.valueOf(row.getString("step")),
                BuildReleaseStepStatus.valueOf(row.getString("status")),
                row.getString("detail"),
                Instant.ofEpochMilli(row.getLong("occurred_at_epoch_millis")));
    }

    private static UUID uuid(ResultSet row, String column) throws SQLException {
        String value = row.getString(column);
        return value == null ? null : UUID.fromString(value);
    }
}
