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

import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionRevision;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionRevisionStore;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionSnapshot;
import com.lightningpom.platform.infra.jdbc.DatabaseVendor;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/** JDBC persistence for immutable pipeline definition revisions. */
public class JdbcPipelineDefinitionRevisionStore implements PipelineDefinitionRevisionStore {

    private static final String COLUMNS =
            "tenant_id, definition_id, version, definition_json, change_summary, created_by, created_at_epoch_millis";
    private static final String SELECT_BY_VERSION = "SELECT " + COLUMNS + " FROM pipeline_definition_revision"
            + " WHERE tenant_id = ? AND definition_id = ? AND version = ?";
    private static final String SELECT_REVISIONS =
            "SELECT " + COLUMNS + " FROM pipeline_definition_revision" + " WHERE tenant_id = ? AND definition_id = ?";
    private static final String SELECT_COUNT_REVISIONS =
            "SELECT COUNT(*) FROM pipeline_definition_revision" + " WHERE tenant_id = ? AND definition_id = ?";
    private static final String INSERT_REVISION =
            "INSERT INTO pipeline_definition_revision (" + COLUMNS + ") VALUES (?, ?, ?, ?, ?, ?, ?)";
    private static final String DELETE_OLD_REVISIONS =
            "DELETE FROM pipeline_definition_revision WHERE tenant_id = ? AND definition_id = ?"
                    + " AND created_at_epoch_millis < ?";
    private static final String DELETE_EXCESS_REVISIONS_MYSQL =
            "DELETE FROM pipeline_definition_revision WHERE tenant_id = ? AND definition_id = ?"
                    + " AND version NOT IN (SELECT version FROM ("
                    + " SELECT version FROM pipeline_definition_revision"
                    + " WHERE tenant_id = ? AND definition_id = ? ORDER BY version DESC LIMIT ?"
                    + " ) AS retained_revisions)";
    private static final String DELETE_EXCESS_REVISIONS_SQLITE =
            "DELETE FROM pipeline_definition_revision WHERE tenant_id = ? AND definition_id = ?"
                    + " AND version NOT IN (SELECT version FROM pipeline_definition_revision"
                    + " WHERE tenant_id = ? AND definition_id = ? ORDER BY version DESC LIMIT ?)";
    private static final RowMapper<PipelineDefinitionRevision> MAPPER_ROW = (row, index) -> map(row);

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final JdbcTemplate jdbc;
    private final DatabaseVendor vendor;

    public JdbcPipelineDefinitionRevisionStore(JdbcTemplate jdbc, DatabaseVendor vendor) {
        this.jdbc = jdbc;
        this.vendor = vendor;
    }

    @Override
    public Optional<PipelineDefinitionRevision> find(UUID tenantId, UUID definitionId, int version) {
        return jdbc.query(SELECT_BY_VERSION, MAPPER_ROW, tenantId.toString(), definitionId.toString(), version).stream()
                .findFirst();
    }

    @Override
    public Optional<PipelineDefinitionSnapshot> findSnapshot(UUID tenantId, UUID definitionId, int version) {
        return find(tenantId, definitionId, version).map(revision -> {
            try {
                return MAPPER.readValue(revision.definitionJson(), PipelineDefinitionSnapshot.class);
            } catch (JacksonException invalid) {
                throw new IllegalStateException("stored pipeline revision is invalid", invalid);
            }
        });
    }

    @Override
    public List<PipelineDefinitionRevision> revisions(
            UUID tenantId, UUID definitionId, Long beforeVersion, int limit, long offset) {
        String sql = SELECT_REVISIONS;
        List<Object> args = new ArrayList<>();
        args.add(tenantId.toString());
        args.add(definitionId.toString());
        if (beforeVersion != null) {
            sql += " AND version < ?";
            args.add(beforeVersion);
        }
        sql += " ORDER BY version DESC LIMIT ? OFFSET ?";
        args.add(limit);
        args.add(offset);
        return jdbc.query(sql, MAPPER_ROW, args.toArray());
    }

    @Override
    public int count(UUID tenantId, UUID definitionId, Long beforeVersion) {
        String sql = SELECT_COUNT_REVISIONS;
        List<Object> args = new ArrayList<>();
        args.add(tenantId.toString());
        args.add(definitionId.toString());
        if (beforeVersion != null) {
            sql += " AND version < ?";
            args.add(beforeVersion);
        }
        Integer count = jdbc.queryForObject(sql, Integer.class, args.toArray());
        return count == null ? 0 : count;
    }

    @Override
    public void create(PipelineDefinitionRevision revision) {
        jdbc.update(
                INSERT_REVISION,
                revision.tenantId().toString(),
                revision.definitionId().toString(),
                revision.version(),
                revision.definitionJson(),
                revision.changeSummary(),
                revision.createdBy(),
                revision.createdAt().toEpochMilli());
    }

    @Override
    public int deleteOlderThan(UUID tenantId, UUID definitionId, Instant before) {
        return jdbc.update(DELETE_OLD_REVISIONS, tenantId.toString(), definitionId.toString(), before.toEpochMilli());
    }

    @Override
    public int deleteExcess(UUID tenantId, UUID definitionId, int keepLatest) {
        // SQLite and PostgreSQL accept the same delete shape; MySQL needs the derived-table wrapper
        // around its LIMIT subquery.
        String sql = switch (vendor) {
            case MYSQL -> DELETE_EXCESS_REVISIONS_MYSQL;
            case SQLITE, POSTGRESQL -> DELETE_EXCESS_REVISIONS_SQLITE;
        };
        return jdbc.update(
                sql,
                tenantId.toString(),
                definitionId.toString(),
                tenantId.toString(),
                definitionId.toString(),
                keepLatest);
    }

    private static PipelineDefinitionRevision map(ResultSet row) throws SQLException {
        return new PipelineDefinitionRevision(
                UUID.fromString(row.getString("tenant_id")),
                UUID.fromString(row.getString("definition_id")),
                row.getInt("version"),
                row.getString("definition_json"),
                row.getString("change_summary"),
                row.getString("created_by"),
                Instant.ofEpochMilli(row.getLong("created_at_epoch_millis")));
    }
}
