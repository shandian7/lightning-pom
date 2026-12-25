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
package com.lightningpom.pipeline.controlplane.pipeline.view;

import com.fasterxml.jackson.annotation.JsonUnwrapped;
import com.lightningpom.pipeline.controlplane.api.groups.PipelineRunViewGroups.StageViewAttemptInfo;
import com.lightningpom.pipeline.controlplane.api.groups.PipelineRunViewGroups.StageViewCancel;
import com.lightningpom.pipeline.controlplane.api.groups.PipelineRunViewGroups.StageViewConfig;
import com.lightningpom.pipeline.controlplane.api.groups.PipelineRunViewGroups.StageViewEvaluation;
import com.lightningpom.pipeline.controlplane.api.groups.PipelineRunViewGroups.StageViewFailure;
import com.lightningpom.pipeline.controlplane.api.groups.PipelineRunViewGroups.StageViewIdentity;
import com.lightningpom.pipeline.controlplane.api.groups.PipelineRunViewGroups.StageViewLifecycle;
import com.lightningpom.pipeline.controlplane.api.groups.PipelineRunViewGroups.StageViewNotification;
import com.lightningpom.pipeline.controlplane.api.groups.PipelineRunViewGroups.StageViewQueue;
import com.lightningpom.pipeline.controlplane.api.groups.PipelineRunViewGroups.StageViewRetry;
import com.lightningpom.pipeline.controlplane.api.groups.PipelineRunViewGroups.StageViewRuntime;
import com.lightningpom.pipeline.controlplane.api.groups.PipelineRunViewGroups.StageViewTargetRef;
import com.lightningpom.pipeline.controlplane.pipeline.view.PipelineRunViews.PipelineApprovalView;
import com.lightningpom.pipeline.core.pipeline.PipelineCancelResult;
import com.lightningpom.pipeline.core.pipeline.PipelineNotificationStatus;
import com.lightningpom.pipeline.core.pipeline.PipelineQueueState;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRowRole;
import com.lightningpom.pipeline.core.pipeline.PipelineStageStatus;
import com.lightningpom.pipeline.core.pipeline.PipelineTargetKind;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@SuppressWarnings("PMD.ExcessiveParameterList")
public record PipelineStageView(
        @JsonUnwrapped StageViewIdentity identity,
        @JsonUnwrapped StageViewConfig configSnapshot,
        @JsonUnwrapped StageViewTargetRef targetRef,
        @JsonUnwrapped StageViewRuntime runtimeRefs,
        @JsonUnwrapped StageViewFailure failure,
        @JsonUnwrapped StageViewCancel cancelInfo,
        @JsonUnwrapped StageViewLifecycle lifecycle,
        @JsonUnwrapped StageViewNotification notification,
        @JsonUnwrapped StageViewAttemptInfo attemptInfo,
        @JsonUnwrapped StageViewRetry retryInfo,
        @JsonUnwrapped StageViewEvaluation evaluation,
        @JsonUnwrapped StageViewQueue queueInfo) {
    public PipelineStageView(
            UUID stageRunId,
            String stageKey,
            int attempt,
            String targetKey,
            PipelineStageStatus status,
            int configVersion,
            String configJson,
            String resolvedConfigJson,
            PipelineTargetKind targetKind,
            UUID targetId,
            UUID upstreamStageRunId,
            UUID buildRunId,
            UUID releaseBatchId,
            List<UUID> releaseBatchIds,
            UUID scriptRunId,
            UUID commandRunId,
            UUID notificationDeliveryId,
            UUID runnerId,
            String reason,
            String errorCode,
            String errorMessage,
            Long cancelRequestedAtEpochMillis,
            PipelineCancelResult cancelAckResult,
            Long cancelAckAtEpochMillis,
            Long startedAtEpochMillis,
            Long endedAtEpochMillis,
            PipelineNotificationStatus notificationStatus,
            Integer notificationAttempts,
            String notificationLastError,
            PipelineApprovalView approval,
            UUID attemptStageRunId,
            PipelineStageRowRole rowRole,
            String instanceKey,
            int instanceIndex,
            String matrixValuesJson,
            UUID aggregateStageRunId,
            UUID parentStageRunId,
            int maxAttempts,
            int currentAttempt,
            Long nextRetryAtEpochMillis,
            String lastFailureCode,
            String conditionResult,
            String joinResult,
            Map<String, Object> outputs,
            String concurrencyKey,
            PipelineQueueState queueState,
            int priority,
            Long queuedAtEpochMillis,
            Long queueExpiresAtEpochMillis,
            String claimToken,
            Long claimExpiresAtEpochMillis) {
        this(
                new StageViewIdentity(stageRunId, stageKey, attempt, targetKey, status),
                new StageViewConfig(configVersion, configJson, resolvedConfigJson),
                new StageViewTargetRef(
                        targetKind, targetId, upstreamStageRunId, buildRunId, releaseBatchId, releaseBatchIds),
                new StageViewRuntime(scriptRunId, commandRunId, notificationDeliveryId, runnerId),
                new StageViewFailure(reason, errorCode, errorMessage),
                new StageViewCancel(cancelRequestedAtEpochMillis, cancelAckResult, cancelAckAtEpochMillis),
                new StageViewLifecycle(startedAtEpochMillis, endedAtEpochMillis),
                new StageViewNotification(notificationStatus, notificationAttempts, notificationLastError, approval),
                new StageViewAttemptInfo(
                        attemptStageRunId,
                        rowRole,
                        instanceKey,
                        instanceIndex,
                        matrixValuesJson,
                        aggregateStageRunId,
                        parentStageRunId),
                new StageViewRetry(maxAttempts, currentAttempt, nextRetryAtEpochMillis, lastFailureCode),
                new StageViewEvaluation(conditionResult, joinResult, outputs, concurrencyKey),
                new StageViewQueue(
                        queueState,
                        priority,
                        queuedAtEpochMillis,
                        queueExpiresAtEpochMillis,
                        claimToken,
                        claimExpiresAtEpochMillis));
    }

    public UUID stageRunId() {
        return identity.stageRunId();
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

    public PipelineStageStatus status() {
        return identity.status();
    }

    public int configVersion() {
        return configSnapshot.configVersion();
    }

    public String configJson() {
        return configSnapshot.configJson();
    }

    public String resolvedConfigJson() {
        return configSnapshot.resolvedConfigJson();
    }

    public PipelineTargetKind targetKind() {
        return targetRef.targetKind();
    }

    public UUID targetId() {
        return targetRef.targetId();
    }

    public UUID upstreamStageRunId() {
        return targetRef.upstreamStageRunId();
    }

    public UUID buildRunId() {
        return targetRef.buildRunId();
    }

    public UUID releaseBatchId() {
        return targetRef.releaseBatchId();
    }

    public List<UUID> releaseBatchIds() {
        return targetRef.releaseBatchIds();
    }

    public UUID scriptRunId() {
        return runtimeRefs.scriptRunId();
    }

    public UUID commandRunId() {
        return runtimeRefs.commandRunId();
    }

    public UUID notificationDeliveryId() {
        return runtimeRefs.notificationDeliveryId();
    }

    public UUID runnerId() {
        return runtimeRefs.runnerId();
    }

    public String reason() {
        return failure.reason();
    }

    public String errorCode() {
        return failure.errorCode();
    }

    public String errorMessage() {
        return failure.errorMessage();
    }

    public Long cancelRequestedAtEpochMillis() {
        return cancelInfo.cancelRequestedAtEpochMillis();
    }

    public PipelineCancelResult cancelAckResult() {
        return cancelInfo.cancelAckResult();
    }

    public Long cancelAckAtEpochMillis() {
        return cancelInfo.cancelAckAtEpochMillis();
    }

    public Long startedAtEpochMillis() {
        return lifecycle.startedAtEpochMillis();
    }

    public Long endedAtEpochMillis() {
        return lifecycle.endedAtEpochMillis();
    }

    public PipelineNotificationStatus notificationStatus() {
        return notification.notificationStatus();
    }

    public Integer notificationAttempts() {
        return notification.notificationAttempts();
    }

    public String notificationLastError() {
        return notification.notificationLastError();
    }

    public PipelineApprovalView approval() {
        return notification.approval();
    }

    public UUID attemptStageRunId() {
        return attemptInfo.attemptStageRunId();
    }

    public PipelineStageRowRole rowRole() {
        return attemptInfo.rowRole();
    }

    public String instanceKey() {
        return attemptInfo.instanceKey();
    }

    public int instanceIndex() {
        return attemptInfo.instanceIndex();
    }

    public String matrixValuesJson() {
        return attemptInfo.matrixValuesJson();
    }

    public UUID aggregateStageRunId() {
        return attemptInfo.aggregateStageRunId();
    }

    public UUID parentStageRunId() {
        return attemptInfo.parentStageRunId();
    }

    public int maxAttempts() {
        return retryInfo.maxAttempts();
    }

    public int currentAttempt() {
        return retryInfo.currentAttempt();
    }

    public Long nextRetryAtEpochMillis() {
        return retryInfo.nextRetryAtEpochMillis();
    }

    public String lastFailureCode() {
        return retryInfo.lastFailureCode();
    }

    public String conditionResult() {
        return evaluation.conditionResult();
    }

    public String joinResult() {
        return evaluation.joinResult();
    }

    public Map<String, Object> outputs() {
        return evaluation.outputs();
    }

    public String concurrencyKey() {
        return evaluation.concurrencyKey();
    }

    public PipelineQueueState queueState() {
        return queueInfo.queueState();
    }

    public int priority() {
        return queueInfo.priority();
    }

    public Long queuedAtEpochMillis() {
        return queueInfo.queuedAtEpochMillis();
    }

    public Long queueExpiresAtEpochMillis() {
        return queueInfo.queueExpiresAtEpochMillis();
    }

    public String claimToken() {
        return queueInfo.claimToken();
    }

    public Long claimExpiresAtEpochMillis() {
        return queueInfo.claimExpiresAtEpochMillis();
    }
}
