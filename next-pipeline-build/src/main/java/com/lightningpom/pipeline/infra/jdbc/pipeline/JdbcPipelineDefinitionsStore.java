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

import com.lightningpom.core.pipeline.PipelineFailurePolicy;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinition;
import com.lightningpom.pipeline.core.pipeline.PipelineJson;
import com.lightningpom.pipeline.core.pipeline.PipelineNameTakenException;
import com.lightningpom.pipeline.core.pipeline.PipelineStageDefinition;
import com.lightningpom.platform.infra.jdbc.ConstraintViolations;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

/**
 * The definition half of the pipeline store: definitions and their stage rows, read with stages attached and
 * written whole (update replaces the stage set).
 *
 * <p>Split out of {@link JdbcPipelineStore} so the stage/run/log clusters can be reasoned about separately.
 * Every method here is a verbatim move; the SQL text and the predicates are unchanged.
 */
final class JdbcPipelineDefinitionsStore {

    private static final String DEFINITION_COLUMNS =
            "tenant_id, id, name, description, enabled, definition_version, next_run_no, created_by,"
                    + " created_at_epoch_millis, updated_by, updated_at_epoch_millis, deleted_at_epoch_millis,"
                    + " definition_format_version, max_parallel_stages, max_parallel_instances, default_failure_policy,"
                    + " run_timeout_seconds, parameters_json, concurrency_json";
    private static final String STAGE_DEFINITION_COLUMNS =
            "tenant_id, id, definition_id, stage_key, kind, position_index, config_version, config_json,"
                    + " failure_policy, run_if, timeout_seconds, enabled, parallel_group, created_at_epoch_millis,"
                    + " updated_at_epoch_millis, depends_on_json, orchestration_json";

    private static final String INSERT_DEFINITION = "INSERT INTO pipeline_definition (" + DEFINITION_COLUMNS + ")"
            + " VALUES (" + JdbcPipelineSql.placeholders(DEFINITION_COLUMNS.split(",").length) + ")";
    private static final String SELECT_STAGE_DEFINITIONS = "SELECT " + STAGE_DEFINITION_COLUMNS
            + " FROM pipeline_stage_definition" + " WHERE tenant_id = ? AND definition_id = ? ORDER BY position_index";
    private static final String INSERT_STAGE_DEFINITION = "INSERT INTO pipeline_stage_definition ("
            + STAGE_DEFINITION_COLUMNS + ")" + " VALUES ("
            + JdbcPipelineSql.placeholders(STAGE_DEFINITION_COLUMNS.split(",").length) + ")";
    private static final String UPDATE_DEFINITION =
            "UPDATE pipeline_definition SET name = ?, description = ?, enabled = ?, definition_version = ?,"
                    + " updated_by = ?, updated_at_epoch_millis = ?, definition_format_version = ?,"
                    + " max_parallel_stages = ?, max_parallel_instances = ?, default_failure_policy = ?,"
                    + " run_timeout_seconds = ?, parameters_json = ?, concurrency_json = ?"
                    + " WHERE tenant_id = ? AND id = ? AND deleted_at_epoch_millis IS NULL";
    private static final String DELETE_STAGE_DEFINITIONS =
            "DELETE FROM pipeline_stage_definition WHERE tenant_id = ? AND definition_id = ?";
    private static final String UPDATE_DEFINITION_ENABLED =
            "UPDATE pipeline_definition SET enabled = ?, updated_at_epoch_millis = ?"
                    + " WHERE tenant_id = ? AND id = ? AND deleted_at_epoch_millis IS NULL";
    private static final String SOFT_DELETE_DEFINITION =
            "UPDATE pipeline_definition SET deleted_at_epoch_millis = ?, updated_at_epoch_millis = ?"
                    + " WHERE tenant_id = ? AND id = ? AND deleted_at_epoch_millis IS NULL"
                    + " AND NOT EXISTS (SELECT 1 FROM pipeline_run r WHERE r.tenant_id = pipeline_definition.tenant_id"
                    + " AND r.definition_id = pipeline_definition.id AND r.status IN ('QUEUED','RUNNING','PAUSED','CANCELLING'))";

    private static final RowMapper<PipelineDefinition> DEFINITION_MAPPER = JdbcPipelineRows::mapDefinition;
    private static final RowMapper<PipelineStageDefinition> STAGE_DEFINITION_MAPPER =
            JdbcPipelineRows::mapStageDefinition;

    private final JdbcTemplate jdbc;

    JdbcPipelineDefinitionsStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    Optional<PipelineDefinition> findDefinition(UUID tenantId, UUID definitionId) {
        return findDefinition(tenantId, definitionId, true);
    }

    Optional<PipelineDefinition> findDefinitionIncludingDeleted(UUID tenantId, UUID definitionId) {
        return findDefinition(tenantId, definitionId, false);
    }

    private Optional<PipelineDefinition> findDefinition(UUID tenantId, UUID definitionId, boolean excludeDeleted) {
        String predicate =
                " WHERE tenant_id = ? AND id = ?" + (excludeDeleted ? " AND deleted_at_epoch_millis IS NULL" : "");
        return jdbc
                .query(
                        "SELECT " + DEFINITION_COLUMNS + " FROM pipeline_definition" + predicate,
                        DEFINITION_MAPPER,
                        tenantId.toString(),
                        definitionId.toString())
                .stream()
                .findFirst()
                .map(this::withStages);
    }

    Optional<PipelineDefinition> findDefinitionByName(UUID tenantId, String name) {
        return jdbc
                .query(
                        "SELECT " + DEFINITION_COLUMNS + " FROM pipeline_definition WHERE tenant_id = ? AND name = ?",
                        DEFINITION_MAPPER,
                        tenantId.toString(),
                        name)
                .stream()
                .findFirst()
                .map(this::withStages);
    }

    List<PipelineDefinition> definitions(
            UUID tenantId, String name, Boolean enabled, Integer formatVersion, int limit, long offset) {
        DefinitionPredicate filter = definitionPredicate(tenantId, name, enabled, formatVersion);
        filter.args().add(limit);
        filter.args().add(offset);
        String sql = "SELECT " + DEFINITION_COLUMNS + filter.sql()
                + " ORDER BY updated_at_epoch_millis DESC, id LIMIT ? OFFSET ?";
        return jdbc.query(sql, DEFINITION_MAPPER, filter.args().toArray()).stream()
                .map(this::withStages)
                .toList();
    }

    int countDefinitions(UUID tenantId, String name, Boolean enabled, Integer formatVersion) {
        DefinitionPredicate filter = definitionPredicate(tenantId, name, enabled, formatVersion);
        String sql = "SELECT COUNT(*)" + filter.sql();
        Integer count = jdbc.queryForObject(sql, Integer.class, filter.args().toArray());
        return count == null ? 0 : count;
    }

    void createDefinition(PipelineDefinition definition) {
        try {
            jdbc.update(
                    INSERT_DEFINITION,
                    definition.tenantId().toString(),
                    definition.id().toString(),
                    definition.name(),
                    definition.description(),
                    definition.enabled(),
                    definition.definitionVersion(),
                    definition.nextRunNo(),
                    definition.createdBy(),
                    definition.createdAt().toEpochMilli(),
                    definition.updatedBy(),
                    definition.updatedAt().toEpochMilli(),
                    JdbcPipelineSql.instant(definition.deletedAt()),
                    definition.options().formatVersion(),
                    definition.options().maxParallelStages(),
                    definition.options().maxParallelInstances(),
                    definition.options().defaultFailurePolicy().name(),
                    definition.options().runTimeoutSeconds(),
                    PipelineJson.writeParameters(definition.options().parameters()),
                    definition.options().concurrency() == null
                            ? "{}"
                            : PipelineJson.writeConcurrency(definition.options().concurrency()));
        } catch (DataAccessException duplicate) {
            if (ConstraintViolations.isUniqueViolation(duplicate)) {
                throw new PipelineNameTakenException("pipeline name is already used");
            }
            throw duplicate;
        }
        for (PipelineStageDefinition stage : definition.stages()) {
            insertStageDefinition(stage);
        }
    }

    boolean updateDefinition(PipelineDefinition definition) {
        int changed = jdbc.update(
                UPDATE_DEFINITION,
                definition.name(),
                definition.description(),
                definition.enabled(),
                definition.definitionVersion(),
                definition.updatedBy(),
                definition.updatedAt().toEpochMilli(),
                definition.options().formatVersion(),
                definition.options().maxParallelStages(),
                definition.options().maxParallelInstances(),
                definition.options().defaultFailurePolicy().name(),
                definition.options().runTimeoutSeconds(),
                PipelineJson.writeParameters(definition.options().parameters()),
                definition.options().concurrency() == null
                        ? "{}"
                        : PipelineJson.writeConcurrency(definition.options().concurrency()),
                definition.tenantId().toString(),
                definition.id().toString());
        if (changed != 1) {
            return false;
        }
        jdbc.update(
                DELETE_STAGE_DEFINITIONS,
                definition.tenantId().toString(),
                definition.id().toString());
        for (PipelineStageDefinition stage : definition.stages()) {
            insertStageDefinition(stage);
        }
        return true;
    }

    boolean setDefinitionEnabled(UUID tenantId, UUID definitionId, boolean enabled, Instant at) {
        return jdbc.update(
                        UPDATE_DEFINITION_ENABLED,
                        enabled,
                        at.toEpochMilli(),
                        tenantId.toString(),
                        definitionId.toString())
                == 1;
    }

    boolean softDeleteDefinition(UUID tenantId, UUID definitionId, Instant at) {
        return jdbc.update(
                        SOFT_DELETE_DEFINITION,
                        at.toEpochMilli(),
                        at.toEpochMilli(),
                        tenantId.toString(),
                        definitionId.toString())
                == 1;
    }

    private DefinitionPredicate definitionPredicate(
            UUID tenantId, String name, Boolean enabled, Integer formatVersion) {
        StringBuilder predicate =
                new StringBuilder(" FROM pipeline_definition WHERE tenant_id = ? AND deleted_at_epoch_millis IS NULL");
        List<Object> args = new ArrayList<>();
        args.add(tenantId.toString());
        if (name != null && !name.isBlank()) {
            predicate.append(" AND name LIKE ?");
            args.add("%" + name.trim() + "%");
        }
        if (enabled != null) {
            predicate.append(" AND enabled = ?");
            args.add(enabled);
        }
        if (formatVersion != null) {
            predicate.append(" AND definition_format_version = ?");
            args.add(formatVersion);
        }
        return new DefinitionPredicate(predicate.toString(), args);
    }

    private PipelineDefinition withStages(PipelineDefinition definition) {
        List<PipelineStageDefinition> stages = jdbc.query(
                SELECT_STAGE_DEFINITIONS,
                STAGE_DEFINITION_MAPPER,
                definition.tenantId().toString(),
                definition.id().toString());
        return new PipelineDefinition(
                definition.id(),
                definition.tenantId(),
                definition.name(),
                definition.description(),
                definition.enabled(),
                definition.definitionVersion(),
                definition.nextRunNo(),
                definition.createdBy(),
                definition.createdAt(),
                definition.updatedBy(),
                definition.updatedAt(),
                definition.deletedAt(),
                stages,
                definition.options());
    }

    private void insertStageDefinition(PipelineStageDefinition stage) {
        jdbc.update(
                INSERT_STAGE_DEFINITION,
                stage.tenantId().toString(),
                stage.id().toString(),
                stage.definitionId().toString(),
                stage.stageKey(),
                stage.kind().name(),
                stage.positionIndex(),
                stage.configVersion(),
                stage.configJson(),
                stage.failurePolicy() == PipelineFailurePolicy.STOP_PIPELINE
                                || stage.failurePolicy() == PipelineFailurePolicy.STOP_BRANCH
                        ? "STOP"
                        : stage.failurePolicy().name(),
                stage.runIf().name(),
                stage.timeoutSeconds(),
                stage.enabled(),
                stage.parallelGroup(),
                stage.createdAt().toEpochMilli(),
                stage.updatedAt().toEpochMilli(),
                PipelineJson.writeDependencies(stage.dependsOn()),
                PipelineJson.writeStageOrchestration(stage.orchestration(), stage.failurePolicy()));
    }

    private record DefinitionPredicate(String sql, List<Object> args) {}
}
