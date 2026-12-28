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

import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.pipeline.PipelineRunStatus;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineRunPage;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRetryRequest;
import com.lightningpom.platform.infra.jdbc.DatabaseVendor;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

/** The read half of {@link PipelineRunStoreSupport}: projections, paged reads and scalar counts. */
final class PipelineRunStoreQueries {

    private static final RowMapper<PipelineRun> RUN_MAPPER = JdbcPipelineRows::mapRun;

    private static final RowMapper<PipelineStageRetryRequest> STAGE_RETRY_REQUEST_MAPPER =
            (row, index) -> new PipelineStageRetryRequest(
                    UUID.fromString(row.getString("id")),
                    UUID.fromString(row.getString("tenant_id")),
                    UUID.fromString(row.getString("run_id")),
                    UUID.fromString(row.getString("stage_run_id")),
                    row.getString("instance_key"),
                    row.getString("target_key"),
                    row.getString("idempotency_key"),
                    row.getString("request_sha256"),
                    row.getObject("result_attempt", Integer.class),
                    Instant.ofEpochMilli(row.getLong("created_at_epoch_millis")));

    private final JdbcTemplate jdbc;
    private final DatabaseVendor vendor;

    PipelineRunStoreQueries(JdbcTemplate jdbc, DatabaseVendor vendor) {
        this.jdbc = jdbc;
        this.vendor = vendor;
    }

    Optional<PipelineRun> findRun(UUID tenantId, UUID runId) {
        return jdbc
                .query(
                        "SELECT " + JdbcPipelineRows.RUN_COLUMNS + " FROM pipeline_run WHERE tenant_id = ? AND id = ?",
                        RUN_MAPPER,
                        tenantId.toString(),
                        runId.toString())
                .stream()
                .findFirst();
    }

    Optional<PipelineRun> findRunByIdempotency(UUID tenantId, UUID definitionId, String idempotencyKey) {
        return jdbc
                .query(
                        "SELECT " + JdbcPipelineRows.RUN_COLUMNS
                                + " FROM pipeline_run WHERE tenant_id = ? AND definition_id = ?"
                                + " AND idempotency_key = ?",
                        RUN_MAPPER,
                        tenantId.toString(),
                        definitionId.toString(),
                        idempotencyKey)
                .stream()
                .findFirst();
    }

    Optional<PipelineRun> activeRun(UUID tenantId, UUID definitionId) {
        return jdbc
                .query(
                        "SELECT " + JdbcPipelineRows.RUN_COLUMNS
                                + " FROM pipeline_run WHERE tenant_id = ? AND definition_id = ?"
                                + " AND status IN ('QUEUED', 'RUNNING', 'PAUSED', 'CANCELLING') ORDER BY created_at_epoch_millis LIMIT 1",
                        RUN_MAPPER,
                        tenantId.toString(),
                        definitionId.toString())
                .stream()
                .findFirst();
    }

    PipelineRunPage runHistory(UUID tenantId, UUID definitionId, Long beforeRunNo, int limit) {
        List<Object> args = new ArrayList<>();
        args.add(tenantId.toString());
        args.add(definitionId.toString());
        String predicate = " FROM pipeline_run WHERE tenant_id = ? AND definition_id = ?";
        if (beforeRunNo != null) {
            predicate += " AND run_no < ?";
            args.add(beforeRunNo);
        }
        predicate += " ORDER BY run_no DESC LIMIT ?";
        args.add(limit);
        String sql = "SELECT " + JdbcPipelineRows.RUN_COLUMNS + predicate;
        List<PipelineRun> rows = jdbc.query(sql, RUN_MAPPER, args.toArray());
        long next = rows.isEmpty()
                ? (beforeRunNo == null ? 0 : beforeRunNo)
                : rows.getLast().runNo();
        return new PipelineRunPage(rows, next);
    }

    PageResult<PipelineRun> runPage(
            UUID tenantId, UUID definitionId, PipelineRunStatus status, Instant from, Instant to, PageRequest page) {
        List<Object> args = new ArrayList<>();
        StringBuilder predicate = new StringBuilder(" FROM pipeline_run WHERE tenant_id = ?");
        args.add(tenantId.toString());
        if (definitionId != null) {
            predicate.append(" AND definition_id = ?");
            args.add(definitionId.toString());
        }
        if (status != null) {
            predicate.append(" AND status = ?");
            args.add(status.name());
        }
        if (from != null) {
            predicate.append(" AND created_at_epoch_millis >= ?");
            args.add(from.toEpochMilli());
        }
        if (to != null) {
            predicate.append(" AND created_at_epoch_millis <= ?");
            args.add(to.toEpochMilli());
        }
        String countSql = "SELECT COUNT(*)" + predicate;
        Integer total = jdbc.queryForObject(countSql, Integer.class, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(page.size());
        pageArgs.add(page.offset());
        String pageSql = "SELECT " + JdbcPipelineRows.RUN_COLUMNS + predicate
                + " ORDER BY created_at_epoch_millis DESC, id DESC LIMIT ? OFFSET ?";
        List<PipelineRun> rows = jdbc.query(pageSql, RUN_MAPPER, pageArgs.toArray());
        int count = total == null ? 0 : total;
        return new PageResult<>(rows, count, page.size(), page.current(), page.pages(count));
    }

    Optional<PipelineRun> findRunGlobally(UUID runId) {
        return jdbc.query(JdbcPipelineRunStore.SELECT_RUN_GLOBAL, RUN_MAPPER, runId.toString()).stream()
                .findFirst();
    }

    List<PipelineRun> queuedRuns(Instant now, int limit) {
        return jdbc.query(JdbcPipelineRunStore.SELECT_QUEUED_RUNS, RUN_MAPPER, limit);
    }

    List<PipelineRun> activeRuns(long afterCreatedAtEpochMillis, UUID afterId, int limit) {
        return jdbc.query(
                JdbcPipelineRunStore.SELECT_ACTIVE_RUNS,
                RUN_MAPPER,
                afterCreatedAtEpochMillis,
                afterCreatedAtEpochMillis,
                afterId == null ? "" : afterId.toString(),
                limit);
    }

    int countActiveRuns(UUID tenantId) {
        Integer count = jdbc.queryForObject(
                JdbcPipelineSql.currentRead(vendor, JdbcPipelineRunStore.COUNT_ACTIVE_RUNS_TENANT),
                Integer.class,
                tenantId.toString());
        return count == null ? 0 : count;
    }

    int countActiveRunsByKey(UUID tenantId, String concurrencyKey) {
        Integer count = jdbc.queryForObject(
                JdbcPipelineSql.currentRead(vendor, JdbcPipelineRunStore.COUNT_ACTIVE_RUNS_BY_KEY),
                Integer.class,
                tenantId.toString(),
                concurrencyKey);
        return count == null ? 0 : count;
    }

    int countActiveRunsByDefinition(UUID tenantId, UUID definitionId) {
        Integer count = jdbc.queryForObject(
                JdbcPipelineSql.currentRead(vendor, JdbcPipelineRunStore.COUNT_ACTIVE_RUNS_BY_DEFINITION),
                Integer.class,
                tenantId.toString(),
                definitionId.toString());
        return count == null ? 0 : count;
    }

    int countAllActiveRuns() {
        Integer count = jdbc.queryForObject(
                JdbcPipelineSql.currentRead(vendor, JdbcPipelineRunStore.COUNT_ACTIVE_RUNS_ALL), Integer.class);
        return count == null ? 0 : count;
    }

    int countActiveStages(UUID tenantId) {
        Integer count = jdbc.queryForObject(
                JdbcPipelineSql.currentRead(vendor, JdbcPipelineRunStore.COUNT_ACTIVE_STAGES_TENANT),
                Integer.class,
                tenantId.toString());
        return count == null ? 0 : count;
    }

    int countActiveStagesByDefinition(UUID tenantId, UUID definitionId) {
        Integer count = jdbc.queryForObject(
                JdbcPipelineSql.currentRead(vendor, JdbcPipelineRunStore.COUNT_ACTIVE_STAGES_BY_DEFINITION),
                Integer.class,
                tenantId.toString(),
                definitionId.toString());
        return count == null ? 0 : count;
    }

    int countAllActiveStages() {
        Integer count = jdbc.queryForObject(
                JdbcPipelineSql.currentRead(vendor, JdbcPipelineRunStore.COUNT_ACTIVE_STAGES_ALL), Integer.class);
        return count == null ? 0 : count;
    }

    Optional<PipelineStageRetryRequest> findStageRetryRequest(UUID tenantId, UUID runId, String idempotencyKey) {
        return jdbc
                .query(
                        JdbcPipelineRunStore.SELECT_STAGE_RETRY_REQUEST,
                        STAGE_RETRY_REQUEST_MAPPER,
                        tenantId.toString(),
                        runId.toString(),
                        idempotencyKey)
                .stream()
                .findFirst();
    }

    List<PipelineRun> runsAwaitingCancelAck() {
        return jdbc.query(JdbcPipelineRunStore.SELECT_RUNS_WITH_STAGES, RUN_MAPPER);
    }

    List<PipelineRun> runsAwaitingCancelAckForAgent(UUID tenantId, UUID agentId) {
        return jdbc.query(
                JdbcPipelineRunStore.SELECT_RUN_BY_ID_WITH_STAGES,
                RUN_MAPPER,
                tenantId.toString(),
                agentId.toString(),
                agentId.toString());
    }
}
