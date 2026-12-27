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
import com.lightningpom.pipeline.core.pipeline.PipelineCancelResult;
import com.lightningpom.pipeline.core.pipeline.PipelineLogEncoding;
import java.time.Instant;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

/** The link/cancel/log half of {@link JdbcPipelineStageStore}: sub-run links, cancel bookkeeping and append-only log. */
final class PipelineStageStoreEvents {

    private final JdbcTemplate jdbc;
    private final PipelineStageStoreCommands commands;

    PipelineStageStoreEvents(JdbcTemplate jdbc, PipelineStageStoreCommands commands) {
        this.jdbc = jdbc;
        this.commands = commands;
    }

    @SuppressWarnings("PMD.ExcessiveParameterList")
    boolean linkStage(
            UUID tenantId,
            UUID stageRunId,
            long runToken,
            UUID buildRunId,
            UUID releaseBatchId,
            UUID scriptRunId,
            UUID commandRunId,
            UUID notificationDeliveryId,
            UUID runnerId,
            UUID upstreamStageRunId,
            Instant at) {
        return jdbc.update(
                        JdbcPipelineStageStore.LINK_STAGE_TARGETS,
                        JdbcPipelineSql.uuid(buildRunId),
                        JdbcPipelineSql.uuid(releaseBatchId),
                        JdbcPipelineSql.uuid(scriptRunId),
                        JdbcPipelineSql.uuid(commandRunId),
                        JdbcPipelineSql.uuid(notificationDeliveryId),
                        JdbcPipelineSql.uuid(runnerId),
                        JdbcPipelineSql.uuid(upstreamStageRunId),
                        at.toEpochMilli(),
                        tenantId.toString(),
                        stageRunId.toString(),
                        runToken)
                == 1;
    }

    boolean linkStageSubRun(UUID tenantId, UUID stageRunId, long runToken, UUID subRunId, Instant at) {
        return jdbc.update(
                        JdbcPipelineStageStore.LINK_STAGE_SUBRUN,
                        JdbcPipelineSql.uuid(subRunId),
                        at.toEpochMilli(),
                        tenantId.toString(),
                        stageRunId.toString(),
                        runToken)
                == 1;
    }

    boolean requestStageCancel(UUID tenantId, UUID stageRunId, String ackToken, Instant requestedAt) {
        return jdbc.update(
                        JdbcPipelineStageStore.REQUEST_STAGE_CANCEL,
                        requestedAt.toEpochMilli(),
                        ackToken,
                        requestedAt.toEpochMilli(),
                        tenantId.toString(),
                        stageRunId.toString())
                == 1;
    }

    boolean recordLateCancelAck(
            UUID tenantId,
            UUID runId,
            UUID stageRunId,
            int attempt,
            String ackToken,
            PipelineCancelResult result,
            Instant at) {
        return jdbc.update(
                        JdbcPipelineStageStore.RECORD_LATE_CANCEL_ACK,
                        at.toEpochMilli(),
                        result.name(),
                        ackToken,
                        at.toEpochMilli(),
                        tenantId.toString(),
                        runId.toString(),
                        stageRunId.toString(),
                        attempt,
                        ackToken)
                == 1;
    }

    @SuppressWarnings("PMD.ExcessiveParameterList")
    boolean acknowledgeStageCancel(
            UUID tenantId,
            UUID runId,
            UUID stageRunId,
            int attempt,
            String ackToken,
            PipelineCancelResult result,
            boolean descendantsExited,
            boolean releasePartial,
            Instant at) {
        boolean clean = descendantsExited
                && (result == PipelineCancelResult.EXITED || result == PipelineCancelResult.ALREADY_EXITED);
        String errorCode = clean
                ? null
                : !descendantsExited || result == PipelineCancelResult.TIMEOUT
                        ? "CANCEL_TIMEOUT"
                        : "CANCEL_" + result.name();
        boolean written = jdbc.update(
                        JdbcPipelineStageStore.ACKNOWLEDGE_STAGE_CANCEL,
                        clean,
                        releasePartial,
                        clean,
                        clean,
                        at.toEpochMilli(),
                        result.name(),
                        clean,
                        clean ? "TIMEOUT" : errorCode,
                        at.toEpochMilli(),
                        at.toEpochMilli(),
                        tenantId.toString(),
                        runId.toString(),
                        stageRunId.toString(),
                        attempt,
                        ackToken)
                == 1;
        if (written) {
            commands.mirrorAttemptToAggregate(tenantId, stageRunId, at);
        }
        return written;
    }

    @SuppressWarnings("PMD.ExcessiveParameterList")
    void appendLog(
            UUID tenantId,
            UUID runId,
            UUID stageRunId,
            long runToken,
            long seqStart,
            long seqEnd,
            String content,
            long bytes,
            Instant at) {
        int inserted = jdbc.update(
                JdbcPipelineStageStore.INSERT_LOG_CHUNK,
                tenantId.toString(),
                UUID.randomUUID().toString(),
                runId.toString(),
                stageRunId.toString(),
                seqStart,
                seqEnd,
                PipelineLogEncoding.IDENTITY.name(),
                content,
                bytes,
                at.toEpochMilli(),
                tenantId.toString(),
                stageRunId.toString(),
                tenantId.toString(),
                runId.toString(),
                runToken);
        if (inserted != 1) {
            throw new PipelineConflictException("stale pipeline lease cannot append a log", null);
        }
        int updated = jdbc.update(
                JdbcPipelineStageStore.ADVANCE_LOG_CURSOR,
                seqEnd + 1,
                bytes,
                at.toEpochMilli(),
                tenantId.toString(),
                stageRunId.toString(),
                runToken);
        if (updated != 1) {
            throw new PipelineConflictException("stale pipeline lease cannot advance a log cursor", null);
        }
    }

    boolean updateBuildLogCursor(UUID tenantId, UUID stageRunId, long runToken, long cursor, Instant at) {
        return jdbc.update(
                        JdbcPipelineStageStore.ADVANCE_BUILD_LOG_CURSOR,
                        cursor,
                        at.toEpochMilli(),
                        tenantId.toString(),
                        stageRunId.toString(),
                        runToken)
                == 1;
    }

    boolean markLogTruncated(UUID tenantId, UUID stageRunId, long runToken, Instant at) {
        return jdbc.update(
                        JdbcPipelineStageStore.MARK_LOG_TRUNCATED,
                        at.toEpochMilli(),
                        tenantId.toString(),
                        stageRunId.toString(),
                        runToken)
                == 1;
    }

    int collectLogs(Instant before) {
        return jdbc.update(JdbcPipelineStageStore.DELETE_EXPIRED_LOG_CHUNKS, before.toEpochMilli());
    }

    boolean setRunOutputs(UUID tenantId, UUID runId, String outputsJson, Instant now) {
        return jdbc.update(
                        JdbcPipelineStageStore.SET_RUN_OUTPUTS,
                        outputsJson,
                        now.toEpochMilli(),
                        tenantId.toString(),
                        runId.toString())
                == 1;
    }
}
