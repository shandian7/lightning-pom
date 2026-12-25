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
package com.lightningpom.pipeline.controlplane.api.groups;

import com.lightningpom.core.pipeline.PipelineRunStatus;
import com.lightningpom.core.pipeline.PipelineStageKind;
import com.lightningpom.core.pipeline.PipelineTriggerSource;
import com.lightningpom.pipeline.controlplane.pipeline.view.PipelineRunViews.PipelineApprovalView;
import com.lightningpom.pipeline.core.pipeline.PipelineCancelResult;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineExecutionMode;
import com.lightningpom.pipeline.core.pipeline.PipelineNotificationStatus;
import com.lightningpom.pipeline.core.pipeline.PipelineQueueState;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRowRole;
import com.lightningpom.pipeline.core.pipeline.PipelineStageStatus;
import com.lightningpom.pipeline.core.pipeline.PipelineTargetKind;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public final class PipelineRunViewGroups {

    private PipelineRunViewGroups() {}

    public record RunViewIdentity(
            UUID id, UUID definitionId, int definitionVersion, long runNo, PipelineRunStatus status) {}

    public record RunViewLifecycle(
            PipelineTriggerSource triggerSource,
            String triggeredBy,
            UUID rerunOf,
            Long cancelRequestedAtEpochMillis,
            Long startedAtEpochMillis,
            Long endedAtEpochMillis,
            String errorCode,
            String errorMessage) {}

    public record RunViewDefinition(
            PipelineDefinitionSnapshot definitionSnapshot,
            int formatVersion,
            Integer definitionRevision,
            PipelineExecutionMode executionMode,
            Integer activeSlot) {}

    public record RunViewQueue(
            String concurrencyKey,
            PipelineQueueState queueState,
            Long queuedAtEpochMillis,
            Long queueExpiresAtEpochMillis) {}

    public record RunViewLineage(
            UUID parentRunId, UUID rootRunId, UUID parentStageRunId, int callDepth, int chainDepth) {}

    public record RunViewPayloads(Map<String, Object> parameters, Map<String, Object> outputs) {}

    public record GraphNodeViewIdentity(
            String id, String parentId, String stageKey, PipelineStageKind kind, int positionIndex) {}

    public record GraphNodeViewStatus(
            PipelineStageStatus status, String reason, String errorCode, int currentAttempt, int maxAttempts) {}

    public record GraphNodeViewInstance(
            String instanceKey,
            int instanceIndex,
            String targetKey,
            String matrixValuesJson,
            Long startedAtEpochMillis,
            Long endedAtEpochMillis,
            Long durationMillis) {}

    public record GraphNodeViewResult(
            String conditionResult,
            String joinResult,
            PipelineQueueState queueState,
            String concurrencyKey,
            UUID subRunId,
            UUID subRunTenantId,
            UUID subRunDefinitionId,
            String blockingReason,
            Map<String, Object> outputs) {}

    public record StageViewIdentity(
            UUID stageRunId, String stageKey, int attempt, String targetKey, PipelineStageStatus status) {}

    public record StageViewConfig(int configVersion, String configJson, String resolvedConfigJson) {}

    public record StageViewTargetRef(
            PipelineTargetKind targetKind,
            UUID targetId,
            UUID upstreamStageRunId,
            UUID buildRunId,
            UUID releaseBatchId,
            List<UUID> releaseBatchIds) {}

    public record StageViewRuntime(UUID scriptRunId, UUID commandRunId, UUID notificationDeliveryId, UUID runnerId) {}

    public record StageViewFailure(String reason, String errorCode, String errorMessage) {}

    public record StageViewCancel(
            Long cancelRequestedAtEpochMillis, PipelineCancelResult cancelAckResult, Long cancelAckAtEpochMillis) {}

    public record StageViewLifecycle(Long startedAtEpochMillis, Long endedAtEpochMillis) {}

    public record StageViewNotification(
            PipelineNotificationStatus notificationStatus,
            Integer notificationAttempts,
            String notificationLastError,
            PipelineApprovalView approval) {}

    public record StageViewAttemptInfo(
            UUID attemptStageRunId,
            PipelineStageRowRole rowRole,
            String instanceKey,
            int instanceIndex,
            String matrixValuesJson,
            UUID aggregateStageRunId,
            UUID parentStageRunId) {}

    public record StageViewRetry(
            int maxAttempts, int currentAttempt, Long nextRetryAtEpochMillis, String lastFailureCode) {}

    public record StageViewEvaluation(
            String conditionResult, String joinResult, Map<String, Object> outputs, String concurrencyKey) {}

    public record StageViewQueue(
            PipelineQueueState queueState,
            int priority,
            Long queuedAtEpochMillis,
            Long queueExpiresAtEpochMillis,
            String claimToken,
            Long claimExpiresAtEpochMillis) {}
}
