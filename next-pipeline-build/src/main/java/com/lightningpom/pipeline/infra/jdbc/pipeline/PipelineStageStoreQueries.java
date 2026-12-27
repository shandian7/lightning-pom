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

import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineStageLogChunk;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageSnapshot;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/** The read half of {@link JdbcPipelineStageStore}: stage rows, snapshots and log-chunk cursors. */
final class PipelineStageStoreQueries {

    private static final RowMapper<PipelineStageRun> STAGE_RUN_MAPPER = JdbcPipelineRows::mapStageRun;
    private static final RowMapper<PipelineStageLogChunk> CHUNK_MAPPER = JdbcPipelineRows::mapChunk;

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;

    PipelineStageStoreQueries(JdbcTemplate jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    List<PipelineStageRun> stages(UUID tenantId, UUID runId) {
        return jdbc.query(
                JdbcPipelineStageStore.SELECT_STAGE_RUNS, STAGE_RUN_MAPPER, tenantId.toString(), runId.toString());
    }

    List<PipelineStageSnapshot> runStageSnapshots(UUID tenantId, UUID runId) {
        List<String> snapshots = jdbc.queryForList(
                JdbcPipelineStageStore.SELECT_STAGE_SNAPSHOT, String.class, tenantId.toString(), runId.toString());
        if (snapshots.isEmpty()) {
            return List.of();
        }
        try {
            PipelineDefinitionSnapshot snapshot =
                    mapper.readValue(snapshots.getFirst(), PipelineDefinitionSnapshot.class);
            return snapshot.stages();
        } catch (JacksonException invalid) {
            throw new IllegalStateException("pipeline definition snapshot is invalid", invalid);
        }
    }

    PipelineStageSnapshot stageSnapshot(UUID tenantId, UUID runId, String stageKey) {
        return runStageSnapshots(tenantId, runId).stream()
                .filter(stage -> stage.stageKey().equals(stageKey))
                .findFirst()
                .orElse(null);
    }

    Optional<PipelineStageRun> findStage(UUID tenantId, UUID stageRunId) {
        return jdbc
                .query(
                        JdbcPipelineStageStore.SELECT_STAGE_BY_ID,
                        STAGE_RUN_MAPPER,
                        tenantId.toString(),
                        stageRunId.toString())
                .stream()
                .findFirst();
    }

    Optional<PipelineStageRun> findStageByBuildRun(UUID tenantId, UUID buildRunId) {
        return jdbc
                .query(
                        JdbcPipelineStageStore.SELECT_STAGE_BY_BUILD_RUN,
                        STAGE_RUN_MAPPER,
                        tenantId.toString(),
                        buildRunId.toString())
                .stream()
                .findFirst();
    }

    Optional<PipelineStageRun> findStageByCommandId(UUID tenantId, String commandId) {
        return jdbc
                .query(
                        "SELECT " + JdbcPipelineStageStore.STAGE_RUN_COLUMNS_QUALIFIED
                                + " FROM pipeline_stage_run s"
                                + " JOIN command_run c ON c.tenant_id = s.tenant_id AND c.id = s.command_run_id"
                                + " WHERE s.tenant_id = ? AND c.command_id = ?"
                                + " ORDER BY s.created_at_epoch_millis DESC LIMIT 1",
                        STAGE_RUN_MAPPER,
                        tenantId.toString(),
                        commandId)
                .stream()
                .findFirst();
    }

    List<PipelineStageRun> dueStages(Instant now) {
        return jdbc.query(JdbcPipelineStageStore.SELECT_DUE_STAGES, STAGE_RUN_MAPPER, now.toEpochMilli());
    }

    List<PipelineStageLogChunk> logs(UUID tenantId, UUID stageRunId, Integer attempt, long afterSeq, int limit) {
        String sql = JdbcPipelineStageStore.SELECT_LOG_CHUNKS;
        List<Object> args = new ArrayList<>();
        args.add(tenantId.toString());
        args.add(stageRunId.toString());
        if (attempt != null) {
            sql += " AND attempt = ?";
            args.add(attempt);
        }
        sql += " AND seq_end >= ? ORDER BY seq_start LIMIT ?";
        args.add(afterSeq);
        args.add(limit);
        return jdbc.query(sql, CHUNK_MAPPER, args.toArray());
    }
}
