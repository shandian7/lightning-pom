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
import com.lightningpom.pipeline.core.pipeline.PipelineQueueState;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRowRole;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageStatus;
import com.lightningpom.pipeline.core.pipeline.PipelineState;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

/** The aggregate-state half of {@link JdbcPipelineStageStore}: stage creation, transitions and outputs. */
final class PipelineStageStoreCommands {

    private final JdbcTemplate jdbc;
    private final PipelineStageStoreQueries queries;

    PipelineStageStoreCommands(JdbcTemplate jdbc, PipelineStageStoreQueries queries) {
        this.jdbc = jdbc;
        this.queries = queries;
    }

    void createStage(PipelineStageRun stage, long runToken) {
        int inserted = jdbc.update(
                JdbcPipelineStageStore.INSERT_STAGE,
                stage.tenantId().toString(),
                stage.id().toString(),
                stage.runId().toString(),
                JdbcPipelineSql.uuid(stage.stageDefinitionId()),
                stage.stageKey(),
                stage.attempt(),
                stage.targetKey(),
                stage.targetKind() == null ? null : stage.targetKind().name(),
                JdbcPipelineSql.uuid(stage.targetId()),
                stage.status().name(),
                stage.configVersion(),
                stage.configJson(),
                stage.resolvedConfigJson(),
                JdbcPipelineSql.uuid(stage.upstreamStageRunId()),
                JdbcPipelineSql.uuid(stage.buildRunId()),
                JdbcPipelineSql.uuid(stage.releaseBatchId()),
                JdbcPipelineSql.uuid(stage.scriptRunId()),
                JdbcPipelineSql.uuid(stage.commandRunId()),
                JdbcPipelineSql.uuid(stage.notificationDeliveryId()),
                JdbcPipelineSql.uuid(stage.runnerId()),
                stage.logCursor(),
                stage.logBytes(),
                stage.buildLogCursor(),
                stage.logTruncated(),
                stage.artifactCount(),
                stage.errorCode(),
                stage.errorMessage(),
                stage.reason(),
                JdbcPipelineSql.instant(stage.timeoutDeadlineAt()),
                JdbcPipelineSql.instant(stage.cancelRequestedAt()),
                stage.cancelAckToken(),
                JdbcPipelineSql.instant(stage.cancelAckAt()),
                stage.cancelAckResult() == null ? null : stage.cancelAckResult().name(),
                JdbcPipelineSql.instant(stage.startedAt()),
                JdbcPipelineSql.instant(stage.endedAt()),
                stage.createdAt().toEpochMilli(),
                stage.updatedAt().toEpochMilli(),
                null,
                stage.execution().instanceKey(),
                stage.execution().instanceIndex(),
                stage.execution().matrixValuesJson(),
                stage.execution().maxAttempts(),
                stage.execution().currentAttempt(),
                JdbcPipelineSql.instant(stage.execution().nextRetryAt()),
                stage.execution().lastFailureCode(),
                stage.execution().rowRole().name(),
                JdbcPipelineSql.uuid(stage.execution().aggregateStageRunId()),
                JdbcPipelineSql.uuid(stage.execution().parentStageRunId()),
                JdbcPipelineSql.uuid(stage.execution().subRunId()),
                stage.execution().conditionResult(),
                stage.execution().joinResult(),
                stage.execution().outputsJson(),
                stage.execution().concurrencyKey(),
                stage.execution().queueState().name(),
                stage.execution().priority(),
                JdbcPipelineSql.instant(stage.execution().queuedAt()),
                JdbcPipelineSql.instant(stage.execution().queueExpiresAt()),
                stage.execution().claimToken(),
                JdbcPipelineSql.instant(stage.execution().claimExpiresAt()),
                stage.tenantId().toString(),
                stage.runId().toString(),
                runToken);
        if (inserted != 1) {
            throw new PipelineConflictException("stale pipeline lease cannot create a stage", null);
        }
    }

    boolean startStage(UUID tenantId, UUID stageRunId, long runToken, Instant startedAt, Instant deadline) {
        return jdbc.update(
                        JdbcPipelineStageStore.START_STAGE,
                        startedAt.toEpochMilli(),
                        deadline.toEpochMilli(),
                        startedAt.toEpochMilli(),
                        tenantId.toString(),
                        stageRunId.toString(),
                        runToken)
                == 1;
    }

    boolean queueStage(
            UUID tenantId,
            UUID stageRunId,
            PipelineQueueState state,
            Instant queuedAt,
            Instant expiresAt,
            String claimToken,
            Instant claimExpiresAt,
            Instant now) {
        return jdbc.update(
                        JdbcPipelineStageStore.QUEUE_STAGE,
                        state.name(),
                        JdbcPipelineSql.instant(queuedAt),
                        JdbcPipelineSql.instant(expiresAt),
                        claimToken,
                        JdbcPipelineSql.instant(claimExpiresAt),
                        now.toEpochMilli(),
                        tenantId.toString(),
                        stageRunId.toString())
                == 1;
    }

    boolean waitStageApproval(
            UUID tenantId, UUID runId, UUID stageRunId, long token, Instant approvalDeadline, Instant now) {
        boolean waiting = jdbc.update(
                        JdbcPipelineStageStore.WAIT_STAGE_APPROVAL,
                        approvalDeadline.toEpochMilli(),
                        now.toEpochMilli(),
                        tenantId.toString(),
                        runId.toString(),
                        stageRunId.toString(),
                        token)
                == 1;
        if (waiting) {
            mirrorAttemptToAggregate(tenantId, stageRunId, now);
        }
        return waiting;
    }

    boolean requestStageTimeout(UUID tenantId, UUID stageRunId, String ackToken, Instant now) {
        return jdbc.update(
                        JdbcPipelineStageStore.REQUEST_STAGE_TIMEOUT,
                        now.toEpochMilli(),
                        ackToken,
                        now.toEpochMilli(),
                        tenantId.toString(),
                        stageRunId.toString())
                == 1;
    }

    @SuppressWarnings("PMD.ExcessiveParameterList")
    boolean updateStageAggregate(
            UUID tenantId,
            UUID aggregateStageRunId,
            PipelineStageStatus status,
            String errorCode,
            String errorMessage,
            String reason,
            int currentAttempt,
            Instant nextRetryAt,
            String lastFailureCode,
            String outputsJson,
            Instant endedAt,
            Instant now) {
        return jdbc.update(
                        JdbcPipelineStageStore.UPDATE_STAGE_AGGREGATE,
                        status.name(),
                        errorCode,
                        errorMessage,
                        reason,
                        currentAttempt,
                        JdbcPipelineSql.instant(nextRetryAt),
                        lastFailureCode,
                        outputsJson,
                        JdbcPipelineSql.instant(endedAt),
                        status == PipelineStageStatus.QUEUED
                                ? PipelineQueueState.WAITING.name()
                                : status == PipelineStageStatus.RUNNING ? PipelineQueueState.ADMITTED.name() : null,
                        now.toEpochMilli(),
                        tenantId.toString(),
                        aggregateStageRunId.toString())
                == 1;
    }

    boolean setStageGraphState(UUID tenantId, UUID stageRunId, String conditionResult, String joinResult, Instant now) {
        return jdbc.update(
                        JdbcPipelineStageStore.SET_STAGE_GRAPH_STATE,
                        conditionResult,
                        joinResult,
                        now.toEpochMilli(),
                        tenantId.toString(),
                        stageRunId.toString())
                == 1;
    }

    boolean resetStageForRetry(
            UUID tenantId,
            UUID runId,
            UUID stageRunId,
            long runToken,
            PipelineStageStatus status,
            Instant nextRetryAt,
            String outputsJson,
            Instant now) {
        return jdbc.update(
                        JdbcPipelineStageStore.RESET_STAGE_FOR_RETRY,
                        status.name(),
                        JdbcPipelineSql.instant(nextRetryAt),
                        outputsJson,
                        status == PipelineStageStatus.QUEUED ? PipelineQueueState.WAITING.name() : null,
                        now.toEpochMilli(),
                        tenantId.toString(),
                        runId.toString(),
                        stageRunId.toString(),
                        runToken)
                == 1;
    }

    boolean setStageInstancePlan(UUID tenantId, UUID stageRunId, String instancePlanJson, Instant now) {
        return jdbc.update(
                        JdbcPipelineStageStore.SET_STAGE_INSTANCE_PLAN,
                        instancePlanJson,
                        now.toEpochMilli(),
                        tenantId.toString(),
                        stageRunId.toString())
                == 1;
    }

    boolean setStageOutputs(UUID tenantId, UUID stageRunId, String outputsJson, Instant now) {
        return jdbc.update(
                        JdbcPipelineStageStore.SET_STAGE_OUTPUTS,
                        outputsJson,
                        now.toEpochMilli(),
                        tenantId.toString(),
                        stageRunId.toString())
                == 1;
    }

    boolean setStageOutputsIfActive(
            UUID tenantId, UUID runId, UUID stageRunId, long runToken, String outputsJson, Instant now) {
        return jdbc.update(
                        JdbcPipelineStageStore.SET_STAGE_OUTPUTS_IF_ACTIVE,
                        outputsJson,
                        now.toEpochMilli(),
                        tenantId.toString(),
                        runId.toString(),
                        stageRunId.toString(),
                        runToken)
                == 1;
    }

    @SuppressWarnings("PMD.ExcessiveParameterList")
    boolean finishStage(
            UUID tenantId,
            UUID runId,
            UUID stageRunId,
            long runToken,
            PipelineStageStatus status,
            String errorCode,
            String errorMessage,
            String reason,
            Instant endedAt) {
        // The allowed table is enforced here, not only in the caller that loaded the row first: a stale
        // executor must not be able to move a terminal stage, or a SKIPPED one, to a status the state machine
        // never allows. An empty source set means the target is not a finish destination at all.
        List<String> sources = PipelineState.stageSourcesFor(status).stream()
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
        args.add(reason);
        args.add(endedAt.toEpochMilli());
        args.add(endedAt.toEpochMilli());
        args.add(tenantId.toString());
        args.add(runId.toString());
        args.add(stageRunId.toString());
        args.addAll(sources);
        args.add(runToken);
        boolean written = jdbc.update(
                        JdbcPipelineStageStore.FINISH_STAGE.formatted(JdbcPipelineSql.placeholders(sources.size())),
                        args.toArray())
                == 1;
        if (written) {
            mirrorAttemptToAggregate(tenantId, stageRunId, endedAt);
        }
        return written;
    }

    void mirrorAttemptToAggregate(UUID tenantId, UUID stageRunId, Instant at) {
        PipelineStageRun attempt = queries.findStage(tenantId, stageRunId).orElseThrow();
        if (attempt.rowRole() != PipelineStageRowRole.ATTEMPT || attempt.aggregateStageRunId() == null) {
            return;
        }
        updateStageAggregate(
                tenantId,
                attempt.aggregateStageRunId(),
                attempt.status(),
                attempt.errorCode(),
                attempt.errorMessage(),
                attempt.reason(),
                attempt.currentAttempt(),
                null,
                attempt.errorCode(),
                attempt.execution().outputsJson(),
                attempt.endedAt(),
                at);
    }
}
