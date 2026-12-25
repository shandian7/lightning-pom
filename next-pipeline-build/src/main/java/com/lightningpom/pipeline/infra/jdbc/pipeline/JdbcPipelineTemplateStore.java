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

import com.lightningpom.core.pipeline.PipelineConcurrency;
import com.lightningpom.core.pipeline.PipelineDefinitionOptions;
import com.lightningpom.core.pipeline.PipelineFailurePolicy;
import com.lightningpom.core.pipeline.PipelineParameter;
import com.lightningpom.pipeline.core.pipeline.PipelineJson;
import com.lightningpom.pipeline.core.pipeline.PipelineNameTakenException;
import com.lightningpom.pipeline.core.pipeline.PipelineStageSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineTemplate;
import com.lightningpom.pipeline.core.pipeline.PipelineTemplateStore;
import com.lightningpom.platform.infra.jdbc.ConstraintViolations;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/** JDBC persistence for tenant-local pipeline templates. */
public class JdbcPipelineTemplateStore implements PipelineTemplateStore {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String COLUMNS =
            "tenant_id, id, name, description, template_version, stages_json, created_by, updated_by,"
                    + " created_at_epoch_millis, updated_at_epoch_millis, deleted_at_epoch_millis,"
                    + " definition_format_version, max_parallel_stages, max_parallel_instances,"
                    + " default_failure_policy, run_timeout_seconds, parameters_json, concurrency_json";
    private static final String SELECT_BY_ID = "SELECT " + COLUMNS
            + " FROM pipeline_template WHERE tenant_id = ? AND id = ?" + " AND deleted_at_epoch_millis IS NULL";
    private static final String SELECT_BY_NAME =
            "SELECT " + COLUMNS + " FROM pipeline_template WHERE tenant_id = ? AND name = ?";
    private static final String INSERT_TEMPLATE = "INSERT INTO pipeline_template (" + COLUMNS
            + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
    private static final String UPDATE_TEMPLATE =
            "UPDATE pipeline_template SET name = ?, description = ?, template_version = ?, stages_json = ?,"
                    + " updated_by = ?, updated_at_epoch_millis = ?, definition_format_version = ?,"
                    + " max_parallel_stages = ?, max_parallel_instances = ?, default_failure_policy = ?,"
                    + " run_timeout_seconds = ?, parameters_json = ?, concurrency_json = ?"
                    + " WHERE tenant_id = ? AND id = ? AND template_version = ? AND deleted_at_epoch_millis IS NULL";
    private static final String SOFT_DELETE_TEMPLATE =
            "UPDATE pipeline_template SET deleted_at_epoch_millis = ?, updated_at_epoch_millis = ?"
                    + " WHERE tenant_id = ? AND id = ? AND deleted_at_epoch_millis IS NULL";
    private static final RowMapper<PipelineTemplate> MAPPER_ROW = (row, index) -> map(row);

    private final JdbcTemplate jdbc;

    public JdbcPipelineTemplateStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<PipelineTemplate> find(UUID tenantId, UUID templateId) {
        return jdbc.query(SELECT_BY_ID, MAPPER_ROW, tenantId.toString(), templateId.toString()).stream()
                .findFirst();
    }

    @Override
    public Optional<PipelineTemplate> findByName(UUID tenantId, String name) {
        return jdbc.query(SELECT_BY_NAME, MAPPER_ROW, tenantId.toString(), name).stream()
                .findFirst();
    }

    @Override
    public List<PipelineTemplate> templates(UUID tenantId, String name, int limit, long offset) {
        StringBuilder sql = new StringBuilder("SELECT " + COLUMNS + " FROM pipeline_template WHERE tenant_id = ?"
                + " AND deleted_at_epoch_millis IS NULL");
        List<Object> args = new ArrayList<>();
        args.add(tenantId.toString());
        if (name != null && !name.isBlank()) {
            sql.append(" AND name LIKE ?");
            args.add("%" + name.trim() + "%");
        }
        sql.append(" ORDER BY updated_at_epoch_millis DESC, id LIMIT ? OFFSET ?");
        args.add(limit);
        args.add(offset);
        return jdbc.query(sql.toString(), MAPPER_ROW, args.toArray());
    }

    @Override
    public int countTemplates(UUID tenantId, String name) {
        StringBuilder sql = new StringBuilder(
                "SELECT COUNT(*) FROM pipeline_template WHERE tenant_id = ?" + " AND deleted_at_epoch_millis IS NULL");
        List<Object> args = new ArrayList<>();
        args.add(tenantId.toString());
        if (name != null && !name.isBlank()) {
            sql.append(" AND name LIKE ?");
            args.add("%" + name.trim() + "%");
        }
        Integer count = jdbc.queryForObject(sql.toString(), Integer.class, args.toArray());
        return count == null ? 0 : count;
    }

    @Override
    public void create(PipelineTemplate template) {
        try {
            jdbc.update(
                    INSERT_TEMPLATE,
                    template.tenantId().toString(),
                    template.id().toString(),
                    template.name(),
                    template.description(),
                    template.templateVersion(),
                    PipelineJson.writeStages(template.stages()),
                    template.createdBy(),
                    template.updatedBy(),
                    template.createdAt().toEpochMilli(),
                    template.updatedAt().toEpochMilli(),
                    instant(template.deletedAt()),
                    template.options().formatVersion(),
                    template.options().maxParallelStages(),
                    template.options().maxParallelInstances(),
                    template.options().defaultFailurePolicy().name(),
                    template.options().runTimeoutSeconds(),
                    PipelineJson.writeParameters(template.options().parameters()),
                    template.options().concurrency() == null
                            ? "{}"
                            : PipelineJson.writeConcurrency(template.options().concurrency()));
        } catch (DataAccessException duplicate) {
            if (ConstraintViolations.isUniqueViolation(duplicate)) {
                throw new PipelineNameTakenException("pipeline template name is already used");
            }
            throw duplicate;
        }
    }

    @Override
    public boolean update(PipelineTemplate template, long expectedVersion) {
        return jdbc.update(
                        UPDATE_TEMPLATE,
                        template.name(),
                        template.description(),
                        template.templateVersion(),
                        PipelineJson.writeStages(template.stages()),
                        template.updatedBy(),
                        template.updatedAt().toEpochMilli(),
                        template.options().formatVersion(),
                        template.options().maxParallelStages(),
                        template.options().maxParallelInstances(),
                        template.options().defaultFailurePolicy().name(),
                        template.options().runTimeoutSeconds(),
                        PipelineJson.writeParameters(template.options().parameters()),
                        template.options().concurrency() == null
                                ? "{}"
                                : PipelineJson.writeConcurrency(
                                        template.options().concurrency()),
                        template.tenantId().toString(),
                        template.id().toString(),
                        expectedVersion)
                == 1;
    }

    @Override
    public boolean softDelete(UUID tenantId, UUID templateId, Instant at) {
        return jdbc.update(
                        SOFT_DELETE_TEMPLATE,
                        at.toEpochMilli(),
                        at.toEpochMilli(),
                        tenantId.toString(),
                        templateId.toString())
                == 1;
    }

    private static PipelineTemplate map(ResultSet row) throws SQLException {
        String json = row.getString("stages_json");
        try {
            PipelineStageSnapshot[] stages = MAPPER.readValue(json, PipelineStageSnapshot[].class);
            List<PipelineParameter> parameters = JdbcPipelineJson.parameters(MAPPER, row.getString("parameters_json"));
            PipelineConcurrency concurrency = JdbcPipelineJson.concurrency(MAPPER, row.getString("concurrency_json"));
            PipelineDefinitionOptions options = new PipelineDefinitionOptions(
                    row.getInt("definition_format_version"),
                    row.getInt("max_parallel_stages"),
                    row.getInt("max_parallel_instances"),
                    PipelineFailurePolicy.valueOf(row.getString("default_failure_policy")),
                    row.getInt("run_timeout_seconds"),
                    parameters,
                    concurrency);
            return new PipelineTemplate(
                    UUID.fromString(row.getString("id")),
                    UUID.fromString(row.getString("tenant_id")),
                    row.getString("name"),
                    row.getString("description"),
                    row.getLong("template_version"),
                    List.of(stages),
                    row.getString("created_by"),
                    row.getString("updated_by"),
                    Instant.ofEpochMilli(row.getLong("created_at_epoch_millis")),
                    Instant.ofEpochMilli(row.getLong("updated_at_epoch_millis")),
                    instant(row, "deleted_at_epoch_millis"),
                    options);
        } catch (JacksonException | IllegalArgumentException invalid) {
            throw new IllegalStateException("stored pipeline template is invalid", invalid);
        }
    }

    private static Long instant(Instant at) {
        return at == null ? null : at.toEpochMilli();
    }

    private static Instant instant(ResultSet row, String column) throws SQLException {
        long value = row.getLong(column);
        return row.wasNull() ? null : Instant.ofEpochMilli(value);
    }
}
