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
import com.lightningpom.core.pipeline.PipelineNotFoundException;
import com.lightningpom.core.pipeline.PipelineTriggerSource;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinition;
import com.lightningpom.pipeline.core.pipeline.PipelineDisabledException;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineRunCreation;
import com.lightningpom.platform.infra.jdbc.ConstraintViolations;
import com.lightningpom.platform.infra.jdbc.DatabaseVendor;
import java.util.List;
import java.util.Map;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;

/** Run-number allocation and insert path extracted from {@link PipelineRunStoreSupport}. */
final class PipelineRunCreateSupport {

    private final JdbcTemplate jdbc;
    private final DatabaseVendor vendor;
    private final PipelineRunStoreQueries queries;

    PipelineRunCreateSupport(JdbcTemplate jdbc, DatabaseVendor vendor, PipelineRunStoreQueries queries) {
        this.jdbc = jdbc;
        this.vendor = vendor;
        this.queries = queries;
    }

    PipelineRunCreation createRun(PipelineDefinition definition, PipelineRun requested) {
        Map<String, Object> row = loadDefinitionRow(definition);
        requireRunnable(row, requested);
        PipelineRun existing = existingByIdempotency(definition, requested);
        if (existing != null) {
            return new PipelineRunCreation(existing, true);
        }
        long runNo = allocateRunNo(definition, row, requested);
        PipelineRun allocated = requested.withRunNo(runNo);
        return insertOrResolve(definition, requested, allocated);
    }

    private Map<String, Object> loadDefinitionRow(PipelineDefinition definition) {
        String lock = "SELECT next_run_no, enabled, deleted_at_epoch_millis FROM pipeline_definition"
                + " WHERE tenant_id = ? AND id = ?" + (vendor == DatabaseVendor.SQLITE ? "" : " FOR UPDATE");
        List<Map<String, Object>> rows = jdbc.queryForList(
                lock, definition.tenantId().toString(), definition.id().toString());
        if (rows.isEmpty()) {
            throw new PipelineNotFoundException("pipeline definition not found");
        }
        return rows.getFirst();
    }

    private static void requireRunnable(Map<String, Object> row, PipelineRun requested) {
        if (row.get("deleted_at_epoch_millis") != null && requested.triggerSource() != PipelineTriggerSource.RERUN) {
            throw new PipelineNotFoundException("pipeline definition not found");
        }
        if (!isEnabled(row.get("enabled"))) {
            throw new PipelineDisabledException("pipeline is disabled");
        }
    }

    private static boolean isEnabled(Object enabled) {
        return enabled instanceof Boolean value ? value : enabled instanceof Number number && number.intValue() != 0;
    }

    private PipelineRun existingByIdempotency(PipelineDefinition definition, PipelineRun requested) {
        if (requested.idempotencyKey() == null) {
            return null;
        }
        return queries.findRunByIdempotency(definition.tenantId(), definition.id(), requested.idempotencyKey())
                .orElse(null);
    }

    private long allocateRunNo(PipelineDefinition definition, Map<String, Object> row, PipelineRun requested) {
        long runNo = ((Number) row.get("next_run_no")).longValue();
        boolean rerunDeleted = requested.triggerSource() == PipelineTriggerSource.RERUN;
        int changed = jdbc.update(
                rerunDeleted ? JdbcPipelineRunStore.INCREMENT_RERUN_RUN_NO : JdbcPipelineRunStore.INCREMENT_RUN_NO,
                runNo + 1,
                definition.tenantId().toString(),
                definition.id().toString(),
                // SQLite has no BOOLEAN type and stores 0/1; MySQL and PostgreSQL both take a real boolean.
                vendor == DatabaseVendor.SQLITE ? 1 : true);
        if (changed != 1) {
            throw new PipelineConflictException("pipeline definition changed while creating the run", null);
        }
        return runNo;
    }

    private PipelineRunCreation insertOrResolve(
            PipelineDefinition definition, PipelineRun requested, PipelineRun allocated) {
        try {
            insertRun(allocated);
        } catch (DataAccessException conflict) {
            if (!ConstraintViolations.isUniqueViolation(conflict)) {
                throw conflict;
            }
            PipelineRun existing = existingByIdempotency(definition, requested);
            if (existing != null) {
                return new PipelineRunCreation(existing, true);
            }
            PipelineRun active =
                    queries.activeRun(definition.tenantId(), definition.id()).orElse(null);
            throw new PipelineConflictException(
                    "another pipeline run is already active", active == null ? null : active.id());
        }
        return new PipelineRunCreation(allocated, false);
    }

    private void insertRun(PipelineRun run) {
        jdbc.update(
                JdbcPipelineRunStore.INSERT_RUN,
                run.tenantId().toString(),
                run.id().toString(),
                run.definitionId().toString(),
                run.definitionVersion(),
                run.definitionSnapshotJson(),
                run.runNo(),
                run.status().name(),
                run.triggerSource().name(),
                run.triggeredBy(),
                run.idempotencyKey(),
                JdbcPipelineSql.uuid(run.rerunOf()),
                JdbcPipelineSql.instant(run.cancelRequestedAt()),
                JdbcPipelineSql.instant(run.cancelDeadlineAt()),
                JdbcPipelineSql.instant(run.startedAt()),
                JdbcPipelineSql.instant(run.endedAt()),
                run.errorCode(),
                run.errorMessage(),
                run.leaseOwnerInstanceId(),
                JdbcPipelineSql.instant(run.leaseExpiresAt()),
                JdbcPipelineSql.instant(run.heartbeatAt()),
                run.fencingToken(),
                run.createdAt().toEpochMilli(),
                run.updatedAt().toEpochMilli(),
                JdbcPipelineSql.uuid(run.execution().parentRunId()),
                JdbcPipelineSql.uuid(run.execution().rootRunId()),
                JdbcPipelineSql.uuid(run.execution().parentStageRunId()),
                run.execution().callDepth(),
                run.execution().chainDepth(),
                JdbcPipelineSql.uuid(run.execution().chainTriggerId()),
                run.execution().parametersJson(),
                run.execution().outputsJson(),
                run.execution().concurrencyKey(),
                run.execution().queueState().name(),
                run.execution().priority(),
                JdbcPipelineSql.instant(run.execution().queuedAt()),
                JdbcPipelineSql.instant(run.execution().queueExpiresAt()),
                JdbcPipelineSql.instant(run.execution().chainEnqueuedAt()),
                run.execution().definitionRevision(),
                run.execution().definitionFormatVersion(),
                run.execution().executionMode().name());
    }
}
