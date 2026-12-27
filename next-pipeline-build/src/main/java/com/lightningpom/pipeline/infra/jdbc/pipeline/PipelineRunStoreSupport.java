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
import com.lightningpom.core.pipeline.PipelineRunStatus;
import com.lightningpom.core.pipeline.PipelineTriggerSource;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinition;
import com.lightningpom.pipeline.core.pipeline.PipelineDisabledException;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineRunCreation;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRetryRequest;
import com.lightningpom.pipeline.core.pipeline.PipelineState;
import com.lightningpom.platform.infra.jdbc.ConstraintViolations;
import com.lightningpom.platform.infra.jdbc.DatabaseVendor;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.IntStream;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;

/** The write half of {@link JdbcPipelineRunStore}: creation, lease claims and every state transition. */
final class PipelineRunStoreSupport {

    private static final int MAX_ACTIVE_SLOTS = 100;

    private record RunSlotInput(int formatVersion, String concurrencyKey) {}

    private final JdbcTemplate jdbc;
    private final DatabaseVendor vendor;
    private final JdbcPipelineRunStore.Mirror mirror;
    private final PipelineRunStoreQueries queries;

    PipelineRunStoreSupport(
            JdbcTemplate jdbc,
            DatabaseVendor vendor,
            JdbcPipelineRunStore.Mirror mirror,
            PipelineRunStoreQueries queries) {
        this.jdbc = jdbc;
        this.vendor = vendor;
        this.mirror = mirror;
        this.queries = queries;
    }

    PipelineRunCreation createRun(PipelineDefinition definition, PipelineRun requested) {
        String lock = "SELECT next_run_no, enabled, deleted_at_epoch_millis FROM pipeline_definition"
                + " WHERE tenant_id = ? AND id = ?" + (vendor == DatabaseVendor.SQLITE ? "" : " FOR UPDATE");
        List<Map<String, Object>> rows = jdbc.queryForList(
                lock, definition.tenantId().toString(), definition.id().toString());
        if (rows.isEmpty()) {
            throw new PipelineNotFoundException("pipeline definition not found");
        }
        Map<String, Object> row = rows.getFirst();
        if (row.get("deleted_at_epoch_millis") != null && requested.triggerSource() != PipelineTriggerSource.RERUN) {
            throw new PipelineNotFoundException("pipeline definition not found");
        }
        Object enabled = row.get("enabled");
        boolean isEnabled =
                enabled instanceof Boolean value ? value : enabled instanceof Number number && number.intValue() != 0;
        if (!isEnabled) {
            throw new PipelineDisabledException("pipeline is disabled");
        }
        if (requested.idempotencyKey() != null) {
            PipelineRun existing = queries.findRunByIdempotency(
                            definition.tenantId(), definition.id(), requested.idempotencyKey())
                    .orElse(null);
            if (existing != null) {
                return new PipelineRunCreation(existing, true);
            }
        }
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
        PipelineRun allocated = requested.withRunNo(runNo);
        try {
            insertRun(allocated);
        } catch (DataAccessException conflict) {
            if (ConstraintViolations.isUniqueViolation(conflict)) {
                if (requested.idempotencyKey() != null) {
                    PipelineRun existing = queries.findRunByIdempotency(
                                    definition.tenantId(), definition.id(), requested.idempotencyKey())
                            .orElse(null);
                    if (existing != null) {
                        return new PipelineRunCreation(existing, true);
                    }
                }
                PipelineRun active = queries.activeRun(definition.tenantId(), definition.id())
                        .orElse(null);
                throw new PipelineConflictException(
                        "another pipeline run is already active", active == null ? null : active.id());
            }
            throw conflict;
        }
        return new PipelineRunCreation(allocated, false);
    }

    boolean claimRun(UUID tenantId, UUID runId, long expectedToken, String owner, Instant leaseExpiresAt, Instant now) {
        List<RunSlotInput> inputs = jdbc.query(
                JdbcPipelineRunStore.SELECT_RUN_SLOT_INPUT,
                (row, _) -> new RunSlotInput(row.getInt("definition_format_version"), row.getString("concurrency_key")),
                tenantId.toString(),
                runId.toString());
        if (inputs.isEmpty()) {
            return false;
        }
        RunSlotInput input = inputs.getFirst();
        Integer slot = input.formatVersion() == 2 ? nextActiveSlot(tenantId, input.concurrencyKey()) : null;
        int attempts = input.formatVersion() == 2 ? MAX_ACTIVE_SLOTS : 1;
        // A busy key with every slot taken is a queue decision, not a claim: the caller keeps the run QUEUED.
        for (int attempt = 0; attempt < attempts; attempt++) {
            if (input.formatVersion() == 2 && slot == null) {
                return false;
            }
            try {
                return jdbc.update(
                                JdbcPipelineRunStore.START_RUN,
                                now.toEpochMilli(),
                                slot,
                                owner,
                                leaseExpiresAt.toEpochMilli(),
                                now.toEpochMilli(),
                                now.toEpochMilli(),
                                tenantId.toString(),
                                runId.toString(),
                                expectedToken)
                        == 1;
            } catch (DataAccessException conflict) {
                if (!ConstraintViolations.isUniqueViolation(conflict)) {
                    throw conflict;
                }
                // Another instance took the slot between our read and this update; pick the next free one.
                slot = nextActiveSlot(tenantId, input.concurrencyKey());
            }
        }
        return false;
    }

    private Integer nextActiveSlot(UUID tenantId, String concurrencyKey) {
        if (concurrencyKey == null) {
            return 1;
        }
        List<Integer> occupied = jdbc.queryForList(
                "SELECT active_slot FROM pipeline_run WHERE tenant_id = ? AND concurrency_key = ?"
                        + " AND active_slot IS NOT NULL",
                Integer.class,
                tenantId.toString(),
                concurrencyKey);
        Set<Integer> taken = Set.copyOf(occupied);
        return IntStream.rangeClosed(1, MAX_ACTIVE_SLOTS)
                .filter(slot -> !taken.contains(slot))
                .boxed()
                .findFirst()
                .orElse(null);
    }

    boolean pauseRun(UUID tenantId, UUID runId, long token, Instant now) {
        return jdbc.update(
                        JdbcPipelineRunStore.PAUSE_RUN,
                        now.toEpochMilli(),
                        tenantId.toString(),
                        runId.toString(),
                        token)
                == 1;
    }

    boolean resumeRun(UUID tenantId, UUID runId, long token, Instant leaseExpiresAt, Instant now) {
        return jdbc.update(
                        JdbcPipelineRunStore.RESUME_RUN,
                        leaseExpiresAt.toEpochMilli(),
                        now.toEpochMilli(),
                        now.toEpochMilli(),
                        tenantId.toString(),
                        runId.toString(),
                        token)
                == 1;
    }

    boolean pauseForApproval(
            UUID tenantId,
            UUID runId,
            UUID stageRunId,
            long token,
            Instant approvalDeadline,
            Instant leaseExpiresAt,
            Instant now) {
        int stage = jdbc.update(
                JdbcPipelineRunStore.WAIT_STAGE_APPROVAL_PIPELINE,
                approvalDeadline.toEpochMilli(),
                now.toEpochMilli(),
                tenantId.toString(),
                runId.toString(),
                stageRunId.toString(),
                token);
        if (stage != 1) {
            return false;
        }
        mirror.mirrorAttempt(tenantId, stageRunId, now);
        return jdbc.update(
                        JdbcPipelineRunStore.PAUSE_RUN_FOR_APPROVAL,
                        leaseExpiresAt.toEpochMilli(),
                        now.toEpochMilli(),
                        tenantId.toString(),
                        runId.toString(),
                        token)
                == 1;
    }

    boolean heartbeatRun(UUID tenantId, UUID runId, long token, String owner, Instant leaseExpiresAt, Instant now) {
        return jdbc.update(
                        JdbcPipelineRunStore.RENEW_RUN_LEASE,
                        leaseExpiresAt.toEpochMilli(),
                        now.toEpochMilli(),
                        now.toEpochMilli(),
                        tenantId.toString(),
                        runId.toString(),
                        token,
                        owner)
                == 1;
    }

    boolean reopenRunForStageRetry(
            UUID tenantId,
            UUID runId,
            PipelineRunStatus expectedStatus,
            String owner,
            Instant leaseExpiresAt,
            Instant now) {
        return jdbc.update(
                        JdbcPipelineRunStore.REOPEN_RUN_FOR_STAGE_RETRY,
                        now.toEpochMilli(),
                        now.toEpochMilli(),
                        tenantId.toString(),
                        runId.toString(),
                        expectedStatus.name())
                == 1;
    }

    boolean createStageRetryRequest(PipelineStageRetryRequest request) {
        try {
            return jdbc.update(
                            JdbcPipelineRunStore.INSERT_STAGE_RETRY_REQUEST,
                            request.tenantId().toString(),
                            request.id().toString(),
                            request.runId().toString(),
                            request.stageRunId().toString(),
                            request.instanceKey(),
                            request.targetKey(),
                            request.idempotencyKey(),
                            request.requestSha256(),
                            request.resultAttempt(),
                            request.createdAt().toEpochMilli(),
                            request.tenantId().toString(),
                            request.runId().toString(),
                            request.idempotencyKey())
                    == 1;
        } catch (DataAccessException conflict) {
            if (ConstraintViolations.isUniqueViolation(conflict)) {
                return false;
            }
            throw conflict;
        }
    }

    boolean recoverRun(
            UUID tenantId, UUID runId, long expectedToken, String owner, Instant leaseExpiresAt, Instant now) {
        return jdbc.update(
                        JdbcPipelineRunStore.TAKE_OVER_RUN_LEASE,
                        owner,
                        leaseExpiresAt.toEpochMilli(),
                        now.toEpochMilli(),
                        now.toEpochMilli(),
                        tenantId.toString(),
                        runId.toString(),
                        expectedToken)
                == 1;
    }

    boolean finishRun(
            UUID tenantId,
            UUID runId,
            long token,
            PipelineRunStatus status,
            String errorCode,
            String errorMessage,
            Instant endedAt) {
        List<String> sources = PipelineState.runSourcesFor(status).stream()
                .map(Enum::name)
                .sorted()
                .toList();
        if (sources.isEmpty()) {
            return false;
        }
        List<Object> args = new ArrayList<>();
        args.add(status.name());
        args.add(errorCode);
        args.add(errorMessage);
        args.add(endedAt.toEpochMilli());
        args.add(endedAt.toEpochMilli());
        args.add(tenantId.toString());
        args.add(runId.toString());
        args.addAll(sources);
        args.add(token);
        return jdbc.update(
                        JdbcPipelineRunStore.FINISH_RUN.formatted(JdbcPipelineSql.placeholders(sources.size())),
                        args.toArray())
                == 1;
    }

    boolean requestRunCancel(UUID tenantId, UUID runId, Instant deadline, Instant requestedAt) {
        return jdbc.update(
                        JdbcPipelineRunStore.REQUEST_RUN_CANCEL,
                        requestedAt.toEpochMilli(),
                        deadline.toEpochMilli(),
                        requestedAt.toEpochMilli(),
                        tenantId.toString(),
                        runId.toString())
                == 1;
    }

    boolean requestRunTimeout(UUID tenantId, UUID runId, Instant deadline, Instant requestedAt) {
        return jdbc.update(
                        JdbcPipelineRunStore.REQUEST_RUN_TIMEOUT,
                        requestedAt.toEpochMilli(),
                        deadline.toEpochMilli(),
                        requestedAt.toEpochMilli(),
                        tenantId.toString(),
                        runId.toString())
                == 1;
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
