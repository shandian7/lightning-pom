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
package com.lightningpom.pipeline.core.pipeline;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * One attempt of one stage in one run, with immutable configuration and resolved-parameter snapshots.
 *
 * <p>The former 38 flat components are grouped by meaning (identity, target, config snapshot, outcome, timing)
 * plus the execution row. The old accessor names are kept as delegations so callers do not have to change;
 * new code should use the groups (and the compatibility constructors exist only for existing fixtures).
 */
@SuppressWarnings("PMD.ExcessiveParameterList")
public record PipelineStageRun(
        StageIdentity identity,
        StageTarget target,
        StageConfigSnapshot config,
        StageOutcome outcome,
        StageTiming timing,
        PipelineStageExecution execution) {

    public PipelineStageRun {
        Objects.requireNonNull(identity, "identity");
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(config, "config");
        Objects.requireNonNull(outcome, "outcome");
        Objects.requireNonNull(timing, "timing");
        Objects.requireNonNull(identity.id(), "id");
        Objects.requireNonNull(identity.tenantId(), "tenantId");
        Objects.requireNonNull(identity.runId(), "runId");
        Objects.requireNonNull(identity.stageKey(), "stageKey");
        Objects.requireNonNull(outcome.status(), "status");
        Objects.requireNonNull(config.configJson(), "configJson");
        Objects.requireNonNull(config.resolvedConfigJson(), "resolvedConfigJson");
        Objects.requireNonNull(timing.createdAt(), "createdAt");
        Objects.requireNonNull(timing.updatedAt(), "updatedAt");
        if (identity.targetKey() == null) {
            identity = new StageIdentity(
                    identity.id(),
                    identity.tenantId(),
                    identity.runId(),
                    identity.stageDefinitionId(),
                    identity.stageKey(),
                    identity.attempt(),
                    "");
        }
        execution = execution == null ? PipelineStageExecution.attemptDefaults() : execution;
        if (execution.rowRole() == PipelineStageRowRole.AGGREGATE && identity.attempt() != 0) {
            throw new IllegalArgumentException("an aggregate stage must use attempt 0");
        }
        if (identity.attempt() < 1 && execution.rowRole() != PipelineStageRowRole.AGGREGATE) {
            throw new IllegalArgumentException("attempt must be at least 1");
        }
        if (outcome.status().isTerminal() && timing.endedAt() == null) {
            throw new IllegalArgumentException("a terminal stage carries endedAt");
        }
    }

    public static PipelineStageRun aggregate(
            UUID tenantId,
            UUID runId,
            String stageKey,
            PipelineStageStatus status,
            Instant now,
            PipelineStageExecution execution) {
        return new PipelineStageRun(
                new StageIdentity(UUID.randomUUID(), tenantId, runId, null, stageKey, 0, ""),
                new StageTarget(null, null, null, null, null, null, null, null, null),
                new StageConfigSnapshot(1, "{}", "{}"),
                new StageOutcome(
                        status, 1, 0, 0, false, 0, status == PipelineStageStatus.FAILED ? "FAILED" : null, null, null),
                new StageTiming(null, null, null, null, null, now, status.isTerminal() ? now : null, now, now),
                execution);
    }

    // CPD-OFF: the compatibility constructors intentionally mirror the old flat component list.
    public PipelineStageRun(
            UUID id,
            UUID tenantId,
            UUID runId,
            UUID stageDefinitionId,
            String stageKey,
            int attempt,
            String targetKey,
            PipelineTargetKind targetKind,
            UUID targetId,
            PipelineStageStatus status,
            int configVersion,
            String configJson,
            String resolvedConfigJson,
            UUID upstreamStageRunId,
            UUID buildRunId,
            UUID releaseBatchId,
            UUID scriptRunId,
            UUID commandRunId,
            UUID notificationDeliveryId,
            UUID runnerId,
            long logCursor,
            long logBytes,
            long buildLogCursor,
            boolean logTruncated,
            int artifactCount,
            String errorCode,
            String errorMessage,
            String reason,
            Instant timeoutDeadlineAt,
            Instant cancelRequestedAt,
            String cancelAckToken,
            Instant cancelAckAt,
            PipelineCancelResult cancelAckResult,
            Instant startedAt,
            Instant endedAt,
            Instant createdAt,
            Instant updatedAt) {
        this(
                id,
                tenantId,
                runId,
                stageDefinitionId,
                stageKey,
                attempt,
                targetKey,
                targetKind,
                targetId,
                status,
                configVersion,
                configJson,
                resolvedConfigJson,
                upstreamStageRunId,
                buildRunId,
                releaseBatchId,
                scriptRunId,
                commandRunId,
                notificationDeliveryId,
                runnerId,
                logCursor,
                logBytes,
                buildLogCursor,
                logTruncated,
                artifactCount,
                errorCode,
                errorMessage,
                reason,
                timeoutDeadlineAt,
                cancelRequestedAt,
                cancelAckToken,
                cancelAckAt,
                cancelAckResult,
                startedAt,
                endedAt,
                createdAt,
                updatedAt,
                PipelineStageExecution.attemptDefaults());
    }

    public PipelineStageRun(
            UUID id,
            UUID tenantId,
            UUID runId,
            UUID stageDefinitionId,
            String stageKey,
            int attempt,
            String targetKey,
            PipelineTargetKind targetKind,
            UUID targetId,
            PipelineStageStatus status,
            int configVersion,
            String configJson,
            String resolvedConfigJson,
            UUID upstreamStageRunId,
            UUID buildRunId,
            UUID releaseBatchId,
            UUID scriptRunId,
            UUID commandRunId,
            UUID notificationDeliveryId,
            UUID runnerId,
            long logCursor,
            long logBytes,
            long buildLogCursor,
            boolean logTruncated,
            int artifactCount,
            String errorCode,
            String errorMessage,
            String reason,
            Instant timeoutDeadlineAt,
            Instant cancelRequestedAt,
            String cancelAckToken,
            Instant cancelAckAt,
            PipelineCancelResult cancelAckResult,
            Instant startedAt,
            Instant endedAt,
            Instant createdAt,
            Instant updatedAt,
            PipelineStageExecution execution) {
        this(
                new StageIdentity(id, tenantId, runId, stageDefinitionId, stageKey, attempt, targetKey),
                new StageTarget(
                        targetKind,
                        targetId,
                        upstreamStageRunId,
                        buildRunId,
                        releaseBatchId,
                        scriptRunId,
                        commandRunId,
                        notificationDeliveryId,
                        runnerId),
                new StageConfigSnapshot(configVersion, configJson, resolvedConfigJson),
                new StageOutcome(
                        status,
                        logCursor,
                        logBytes,
                        buildLogCursor,
                        logTruncated,
                        artifactCount,
                        errorCode,
                        errorMessage,
                        reason),
                new StageTiming(
                        timeoutDeadlineAt,
                        cancelRequestedAt,
                        cancelAckToken,
                        cancelAckAt,
                        cancelAckResult,
                        startedAt,
                        endedAt,
                        createdAt,
                        updatedAt),
                execution);
    }
    // CPD-ON

    public UUID id() {
        return identity.id();
    }

    public UUID tenantId() {
        return identity.tenantId();
    }

    public UUID runId() {
        return identity.runId();
    }

    public UUID stageDefinitionId() {
        return identity.stageDefinitionId();
    }

    public String stageKey() {
        return identity.stageKey();
    }

    public int attempt() {
        return identity.attempt();
    }

    public String targetKey() {
        return identity.targetKey();
    }

    public PipelineTargetKind targetKind() {
        return target.targetKind();
    }

    public UUID targetId() {
        return target.targetId();
    }

    public UUID upstreamStageRunId() {
        return target.upstreamStageRunId();
    }

    public UUID buildRunId() {
        return target.buildRunId();
    }

    public UUID releaseBatchId() {
        return target.releaseBatchId();
    }

    public UUID scriptRunId() {
        return target.scriptRunId();
    }

    public UUID commandRunId() {
        return target.commandRunId();
    }

    public UUID notificationDeliveryId() {
        return target.notificationDeliveryId();
    }

    public UUID runnerId() {
        return target.runnerId();
    }

    public int configVersion() {
        return config.configVersion();
    }

    public String configJson() {
        return config.configJson();
    }

    public String resolvedConfigJson() {
        return config.resolvedConfigJson();
    }

    public PipelineStageStatus status() {
        return outcome.status();
    }

    public long logCursor() {
        return outcome.logCursor();
    }

    public long logBytes() {
        return outcome.logBytes();
    }

    public long buildLogCursor() {
        return outcome.buildLogCursor();
    }

    public boolean logTruncated() {
        return outcome.logTruncated();
    }

    public int artifactCount() {
        return outcome.artifactCount();
    }

    public String errorCode() {
        return outcome.errorCode();
    }

    public String errorMessage() {
        return outcome.errorMessage();
    }

    public String reason() {
        return outcome.reason();
    }

    public Instant timeoutDeadlineAt() {
        return timing.timeoutDeadlineAt();
    }

    public Instant cancelRequestedAt() {
        return timing.cancelRequestedAt();
    }

    public String cancelAckToken() {
        return timing.cancelAckToken();
    }

    public Instant cancelAckAt() {
        return timing.cancelAckAt();
    }

    public PipelineCancelResult cancelAckResult() {
        return timing.cancelAckResult();
    }

    public Instant startedAt() {
        return timing.startedAt();
    }

    public Instant endedAt() {
        return timing.endedAt();
    }

    public Instant createdAt() {
        return timing.createdAt();
    }

    public Instant updatedAt() {
        return timing.updatedAt();
    }

    public boolean isTerminal() {
        return outcome.status().isTerminal();
    }

    public PipelineStageRowRole rowRole() {
        return execution.rowRole();
    }

    public UUID aggregateStageRunId() {
        return execution.aggregateStageRunId();
    }

    public int currentAttempt() {
        return execution.currentAttempt();
    }

    public Instant nextRetryAt() {
        return execution.nextRetryAt();
    }
}
