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

import com.lightningpom.core.pipeline.PipelineConflictException;
import com.lightningpom.pipeline.core.pipeline.PipelineCrossTenantArtifactLink;
import com.lightningpom.pipeline.core.pipeline.PipelineCrossTenantArtifactLinkStore;
import com.lightningpom.platform.infra.jdbc.ConstraintViolations;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

/** Append-only JDBC persistence for cross-tenant artifact references. */
public class JdbcPipelineCrossTenantArtifactLinkStore implements PipelineCrossTenantArtifactLinkStore {

    private static final String COLUMNS =
            "id, run_link_id, parent_tenant_id, parent_run_id, parent_stage_run_id, child_tenant_id,"
                    + " child_run_id, child_stage_run_id, artifact_index_id, created_at_epoch_millis";
    private static final String INSERT =
            "INSERT INTO pipeline_cross_tenant_artifact_link (" + COLUMNS + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
    private static final String SELECT = "SELECT " + COLUMNS
            + " FROM pipeline_cross_tenant_artifact_link"
            + " WHERE parent_tenant_id = ? AND parent_run_id = ? AND parent_stage_run_id = ?"
            + " AND child_tenant_id = ? AND child_run_id = ? AND child_stage_run_id = ? AND artifact_index_id = ?";
    private static final RowMapper<PipelineCrossTenantArtifactLink> MAPPER = (row, index) -> map(row);

    private final JdbcTemplate jdbc;

    public JdbcPipelineCrossTenantArtifactLinkStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public PipelineCrossTenantArtifactLink link(PipelineCrossTenantArtifactLink link) {
        try {
            jdbc.update(
                    INSERT,
                    link.id().toString(),
                    link.runLinkId().toString(),
                    link.parentTenantId().toString(),
                    link.parentRunId().toString(),
                    link.parentStageRunId().toString(),
                    link.childTenantId().toString(),
                    link.childRunId().toString(),
                    link.childStageRunId().toString(),
                    link.artifactIndexId().toString(),
                    link.createdAt().toEpochMilli());
            return link;
        } catch (DataAccessException conflict) {
            if (!ConstraintViolations.isUniqueViolation(conflict)) {
                throw conflict;
            }
            PipelineCrossTenantArtifactLink existing = jdbc
                    .query(
                            SELECT,
                            MAPPER,
                            link.parentTenantId().toString(),
                            link.parentRunId().toString(),
                            link.parentStageRunId().toString(),
                            link.childTenantId().toString(),
                            link.childRunId().toString(),
                            link.childStageRunId().toString(),
                            link.artifactIndexId().toString())
                    .stream()
                    .findFirst()
                    .orElseThrow(
                            () -> new PipelineConflictException("cross-tenant artifact link id is already used", null));
            if (!link.runLinkId().equals(existing.runLinkId())) {
                throw new PipelineConflictException(
                        "cross-tenant artifact link conflicts with an existing run link", null);
            }
            return existing;
        }
    }

    private static PipelineCrossTenantArtifactLink map(ResultSet row) throws SQLException {
        return new PipelineCrossTenantArtifactLink(
                UUID.fromString(row.getString("id")),
                UUID.fromString(row.getString("run_link_id")),
                UUID.fromString(row.getString("parent_tenant_id")),
                UUID.fromString(row.getString("parent_run_id")),
                UUID.fromString(row.getString("parent_stage_run_id")),
                UUID.fromString(row.getString("child_tenant_id")),
                UUID.fromString(row.getString("child_run_id")),
                UUID.fromString(row.getString("child_stage_run_id")),
                UUID.fromString(row.getString("artifact_index_id")),
                Instant.ofEpochMilli(row.getLong("created_at_epoch_millis")));
    }
}
