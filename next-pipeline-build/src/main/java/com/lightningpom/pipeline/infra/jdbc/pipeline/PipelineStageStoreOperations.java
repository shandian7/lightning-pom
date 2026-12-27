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

import com.lightningpom.pipeline.core.pipeline.PipelineCancelResult;
import com.lightningpom.pipeline.core.pipeline.PipelineQueueState;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageStatus;
import java.time.Instant;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.ObjectMapper;

/** The state-changing operations of {@link JdbcPipelineStageStore}, forwarded to the query/command/event helpers. */
abstract class PipelineStageStoreOperations {

    protected final PipelineStageStoreQueries queries;
    protected final PipelineStageStoreCommands commands;
    protected final PipelineStageStoreEvents events;

    protected PipelineStageStoreOperations(JdbcTemplate jdbc, ObjectMapper mapper) {
        this.queries = new PipelineStageStoreQueries(jdbc, mapper);
        this.commands = new PipelineStageStoreCommands(jdbc, queries);
        this.events = new PipelineStageStoreEvents(jdbc, commands);
    }

    public void createStage(PipelineStageRun stage, long runToken) {
        commands.createStage(stage, runToken);
    }

    public boolean startStage(UUID tenantId, UUID stageRunId, long runToken, Instant startedAt, Instant deadline) {
        return commands.startStage(tenantId, stageRunId, runToken, startedAt, deadline);
    }

    public boolean queueStage(
            UUID tenantId,
            UUID stageRunId,
            PipelineQueueState state,
            Instant queuedAt,
            Instant expiresAt,
            String claimToken,
            Instant claimExpiresAt,
            Instant now) {
        return commands.queueStage(tenantId, stageRunId, state, queuedAt, expiresAt, claimToken, claimExpiresAt, now);
    }

    public boolean waitStageApproval(
            UUID tenantId, UUID runId, UUID stageRunId, long token, Instant approvalDeadline, Instant now) {
        return commands.waitStageApproval(tenantId, runId, stageRunId, token, approvalDeadline, now);
    }

    public boolean requestStageTimeout(UUID tenantId, UUID stageRunId, String ackToken, Instant now) {
        return commands.requestStageTimeout(tenantId, stageRunId, ackToken, now);
    }

    @SuppressWarnings("PMD.ExcessiveParameterList")
    public boolean updateStageAggregate(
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
        return commands.updateStageAggregate(
                tenantId,
                aggregateStageRunId,
                status,
                errorCode,
                errorMessage,
                reason,
                currentAttempt,
                nextRetryAt,
                lastFailureCode,
                outputsJson,
                endedAt,
                now);
    }

    public boolean setStageGraphState(
            UUID tenantId, UUID stageRunId, String conditionResult, String joinResult, Instant now) {
        return commands.setStageGraphState(tenantId, stageRunId, conditionResult, joinResult, now);
    }

    public boolean resetStageForRetry(
            UUID tenantId,
            UUID runId,
            UUID stageRunId,
            long runToken,
            PipelineStageStatus status,
            Instant nextRetryAt,
            String outputsJson,
            Instant now) {
        return commands.resetStageForRetry(
                tenantId, runId, stageRunId, runToken, status, nextRetryAt, outputsJson, now);
    }

    public boolean setStageInstancePlan(UUID tenantId, UUID stageRunId, String instancePlanJson, Instant now) {
        return commands.setStageInstancePlan(tenantId, stageRunId, instancePlanJson, now);
    }

    public boolean setStageOutputs(UUID tenantId, UUID stageRunId, String outputsJson, Instant now) {
        return commands.setStageOutputs(tenantId, stageRunId, outputsJson, now);
    }

    public boolean setStageOutputsIfActive(
            UUID tenantId, UUID runId, UUID stageRunId, long runToken, String outputsJson, Instant now) {
        return commands.setStageOutputsIfActive(tenantId, runId, stageRunId, runToken, outputsJson, now);
    }

    @SuppressWarnings("PMD.ExcessiveParameterList")
    public boolean finishStage(
            UUID tenantId,
            UUID runId,
            UUID stageRunId,
            long runToken,
            PipelineStageStatus status,
            String errorCode,
            String errorMessage,
            String reason,
            Instant endedAt) {
        return commands.finishStage(
                tenantId, runId, stageRunId, runToken, status, errorCode, errorMessage, reason, endedAt);
    }

    void mirrorAttemptToAggregate(UUID tenantId, UUID stageRunId, Instant at) {
        commands.mirrorAttemptToAggregate(tenantId, stageRunId, at);
    }

    @SuppressWarnings("PMD.ExcessiveParameterList")
    public boolean linkStage(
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
        return events.linkStage(
                tenantId,
                stageRunId,
                runToken,
                buildRunId,
                releaseBatchId,
                scriptRunId,
                commandRunId,
                notificationDeliveryId,
                runnerId,
                upstreamStageRunId,
                at);
    }

    public boolean linkStageSubRun(UUID tenantId, UUID stageRunId, long runToken, UUID subRunId, Instant at) {
        return events.linkStageSubRun(tenantId, stageRunId, runToken, subRunId, at);
    }

    public boolean requestStageCancel(UUID tenantId, UUID stageRunId, String ackToken, Instant requestedAt) {
        return events.requestStageCancel(tenantId, stageRunId, ackToken, requestedAt);
    }

    public boolean recordLateCancelAck(
            UUID tenantId,
            UUID runId,
            UUID stageRunId,
            int attempt,
            String ackToken,
            PipelineCancelResult result,
            Instant at) {
        return events.recordLateCancelAck(tenantId, runId, stageRunId, attempt, ackToken, result, at);
    }

    @SuppressWarnings("PMD.ExcessiveParameterList")
    public boolean acknowledgeStageCancel(
            UUID tenantId,
            UUID runId,
            UUID stageRunId,
            int attempt,
            String ackToken,
            PipelineCancelResult result,
            boolean descendantsExited,
            boolean releasePartial,
            Instant at) {
        return events.acknowledgeStageCancel(
                tenantId, runId, stageRunId, attempt, ackToken, result, descendantsExited, releasePartial, at);
    }

    @SuppressWarnings("PMD.ExcessiveParameterList")
    public void appendLog(
            UUID tenantId,
            UUID runId,
            UUID stageRunId,
            long runToken,
            long seqStart,
            long seqEnd,
            String content,
            long bytes,
            Instant at) {
        events.appendLog(tenantId, runId, stageRunId, runToken, seqStart, seqEnd, content, bytes, at);
    }

    public boolean updateBuildLogCursor(UUID tenantId, UUID stageRunId, long runToken, long cursor, Instant at) {
        return events.updateBuildLogCursor(tenantId, stageRunId, runToken, cursor, at);
    }

    public boolean markLogTruncated(UUID tenantId, UUID stageRunId, long runToken, Instant at) {
        return events.markLogTruncated(tenantId, stageRunId, runToken, at);
    }

    public int collectLogs(Instant before) {
        return events.collectLogs(before);
    }

    boolean setRunOutputs(UUID tenantId, UUID runId, String outputsJson, Instant now) {
        return events.setRunOutputs(tenantId, runId, outputsJson, now);
    }
}
