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
import com.lightningpom.pipeline.core.pipeline.PipelineStageLogChunk;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineStageStatus;
import com.lightningpom.platform.infra.jdbc.DatabaseVendor;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

/** The stage group of the pipeline store facade, forwarded to {@link JdbcPipelineStageStore}. */
public abstract class PipelineStageStoreFacade extends PipelineDefinitionStoreSupport {

    protected final JdbcPipelineStageStore stages;

    protected PipelineStageStoreFacade(JdbcTemplate jdbc, DatabaseVendor vendor) {
        super(jdbc);
        this.stages = new JdbcPipelineStageStore(jdbc, vendor, MAPPER);
    }

    public boolean setRunOutputs(UUID tenantId, UUID runId, String outputsJson, Instant now) {
        return stages.setRunOutputs(tenantId, runId, outputsJson, now);
    }

    public List<PipelineStageRun> stages(UUID tenantId, UUID runId) {
        return stages.stages(tenantId, runId);
    }

    public List<PipelineStageSnapshot> runStageSnapshots(UUID tenantId, UUID runId) {
        return stages.runStageSnapshots(tenantId, runId);
    }

    public PipelineStageSnapshot stageSnapshot(UUID tenantId, UUID runId, String stageKey) {
        return stages.stageSnapshot(tenantId, runId, stageKey);
    }

    public Optional<PipelineStageRun> findStage(UUID tenantId, UUID stageRunId) {
        return stages.findStage(tenantId, stageRunId);
    }

    public Optional<PipelineStageRun> findStageByBuildRun(UUID tenantId, UUID buildRunId) {
        return stages.findStageByBuildRun(tenantId, buildRunId);
    }

    public Optional<PipelineStageRun> findStageByCommandId(UUID tenantId, String commandId) {
        return stages.findStageByCommandId(tenantId, commandId);
    }

    public void createStage(PipelineStageRun stage, long runToken) {
        stages.createStage(stage, runToken);
    }

    public boolean startStage(UUID tenantId, UUID stageRunId, long runToken, Instant startedAt, Instant deadline) {
        return stages.startStage(tenantId, stageRunId, runToken, startedAt, deadline);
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
        return stages.queueStage(tenantId, stageRunId, state, queuedAt, expiresAt, claimToken, claimExpiresAt, now);
    }

    public boolean waitStageApproval(
            UUID tenantId, UUID runId, UUID stageRunId, long token, Instant approvalDeadline, Instant now) {
        return stages.waitStageApproval(tenantId, runId, stageRunId, token, approvalDeadline, now);
    }

    public boolean requestStageTimeout(UUID tenantId, UUID stageRunId, String ackToken, Instant now) {
        return stages.requestStageTimeout(tenantId, stageRunId, ackToken, now);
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
        return stages.updateStageAggregate(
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
        return stages.setStageGraphState(tenantId, stageRunId, conditionResult, joinResult, now);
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
        return stages.resetStageForRetry(tenantId, runId, stageRunId, runToken, status, nextRetryAt, outputsJson, now);
    }

    public boolean setStageInstancePlan(UUID tenantId, UUID stageRunId, String instancePlanJson, Instant now) {
        return stages.setStageInstancePlan(tenantId, stageRunId, instancePlanJson, now);
    }

    public boolean setStageOutputs(UUID tenantId, UUID stageRunId, String outputsJson, Instant now) {
        return stages.setStageOutputs(tenantId, stageRunId, outputsJson, now);
    }

    public boolean setStageOutputsIfActive(
            UUID tenantId, UUID runId, UUID stageRunId, long runToken, String outputsJson, Instant now) {
        return stages.setStageOutputsIfActive(tenantId, runId, stageRunId, runToken, outputsJson, now);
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
        return stages.finishStage(
                tenantId, runId, stageRunId, runToken, status, errorCode, errorMessage, reason, endedAt);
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
        return stages.linkStage(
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
        return stages.linkStageSubRun(tenantId, stageRunId, runToken, subRunId, at);
    }

    public boolean requestStageCancel(UUID tenantId, UUID stageRunId, String ackToken, Instant requestedAt) {
        return stages.requestStageCancel(tenantId, stageRunId, ackToken, requestedAt);
    }

    public boolean recordLateCancelAck(
            UUID tenantId,
            UUID runId,
            UUID stageRunId,
            int attempt,
            String ackToken,
            PipelineCancelResult result,
            Instant at) {
        return stages.recordLateCancelAck(tenantId, runId, stageRunId, attempt, ackToken, result, at);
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
        return stages.acknowledgeStageCancel(
                tenantId, runId, stageRunId, attempt, ackToken, result, descendantsExited, releasePartial, at);
    }

    public List<PipelineStageRun> dueStages(Instant now) {
        return stages.dueStages(now);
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
        stages.appendLog(tenantId, runId, stageRunId, runToken, seqStart, seqEnd, content, bytes, at);
    }

    public boolean updateBuildLogCursor(UUID tenantId, UUID stageRunId, long runToken, long cursor, Instant at) {
        return stages.updateBuildLogCursor(tenantId, stageRunId, runToken, cursor, at);
    }

    public boolean markLogTruncated(UUID tenantId, UUID stageRunId, long runToken, Instant at) {
        return stages.markLogTruncated(tenantId, stageRunId, runToken, at);
    }

    public List<PipelineStageLogChunk> logs(UUID tenantId, UUID stageRunId, Integer attempt, long afterSeq, int limit) {
        return stages.logs(tenantId, stageRunId, attempt, afterSeq, limit);
    }

    public int collectLogs(Instant before) {
        return stages.collectLogs(before);
    }
}
