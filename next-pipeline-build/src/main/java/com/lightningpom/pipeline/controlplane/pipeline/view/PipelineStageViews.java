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

import static com.lightningpom.pipeline.controlplane.pipeline.view.PipelineRunViews.*;

import com.lightningpom.pipeline.controlplane.api.groups.PipelineRunViewGroups.GraphNodeViewIdentity;
import com.lightningpom.pipeline.controlplane.api.groups.PipelineRunViewGroups.GraphNodeViewInstance;
import com.lightningpom.pipeline.controlplane.api.groups.PipelineRunViewGroups.GraphNodeViewResult;
import com.lightningpom.pipeline.controlplane.api.groups.PipelineRunViewGroups.GraphNodeViewStatus;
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
import com.lightningpom.pipeline.core.pipeline.PipelineApproval;
import com.lightningpom.pipeline.core.pipeline.PipelineApprovalStore;
import com.lightningpom.pipeline.core.pipeline.PipelineArtifactStore;
import com.lightningpom.pipeline.core.pipeline.PipelineCrossTenantRunLink;
import com.lightningpom.pipeline.core.pipeline.PipelineNotificationDelivery;
import com.lightningpom.pipeline.core.pipeline.PipelineNotificationStore;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRowRole;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineStageStatus;
import com.lightningpom.pipeline.core.usecase.ViewPipelineUseCase;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import tools.jackson.databind.ObjectMapper;

/** Stage and graph-node view mapping extracted from {@link PipelineRunViewAssembler}. */
final class PipelineStageViews {

    private final PipelineNotificationStore notifications;
    private final PipelineArtifactStore artifacts;
    private final PipelineApprovalStore approvals;
    private final ObjectMapper mapper;

    PipelineStageViews(
            PipelineNotificationStore notifications,
            PipelineArtifactStore artifacts,
            PipelineApprovalStore approvals,
            ObjectMapper mapper) {
        this.notifications = notifications;
        this.artifacts = artifacts;
        this.approvals = approvals;
        this.mapper = mapper;
    }

    PipelineStageView stageView(PipelineStageRun stage, List<PipelineStageRun> rows) {
        PipelineStageRun currentAttempt = stage.rowRole() == PipelineStageRowRole.AGGREGATE
                ? rows.stream()
                        .filter(row -> row.rowRole() == PipelineStageRowRole.ATTEMPT
                                && stage.id().equals(row.aggregateStageRunId())
                                && row.currentAttempt() == stage.currentAttempt())
                        .findFirst()
                        .orElse(null)
                : stage;
        PipelineStageRun executionStage = currentAttempt == null ? stage : currentAttempt;
        PipelineNotificationDelivery delivery = executionStage.notificationDeliveryId() == null
                ? null
                : notifications
                        .notification(executionStage.tenantId(), executionStage.notificationDeliveryId())
                        .orElse(null);
        PipelineApproval approval =
                approvals.find(executionStage.tenantId(), executionStage.id()).orElse(null);
        return new PipelineStageView(
                new StageViewIdentity(stage.id(), stage.stageKey(), stage.attempt(), stage.targetKey(), stage.status()),
                new StageViewConfig(
                        executionStage.configVersion(),
                        executionStage.configJson(),
                        executionStage.resolvedConfigJson()),
                new StageViewTargetRef(
                        executionStage.targetKind(),
                        executionStage.targetId(),
                        executionStage.upstreamStageRunId(),
                        executionStage.buildRunId(),
                        executionStage.releaseBatchId(),
                        artifacts.releaseBatchIds(executionStage.tenantId(), executionStage.id())),
                new StageViewRuntime(
                        executionStage.scriptRunId(),
                        executionStage.commandRunId(),
                        executionStage.notificationDeliveryId(),
                        executionStage.runnerId()),
                new StageViewFailure(stage.reason(), stage.errorCode(), stage.errorMessage()),
                new StageViewCancel(
                        PipelineRunViewAssembler.millis(executionStage.cancelRequestedAt()),
                        executionStage.cancelAckResult(),
                        PipelineRunViewAssembler.millis(executionStage.cancelAckAt())),
                new StageViewLifecycle(
                        PipelineRunViewAssembler.millis(stage.startedAt()),
                        PipelineRunViewAssembler.millis(stage.endedAt())),
                new StageViewNotification(
                        delivery == null ? null : delivery.status(),
                        delivery == null ? null : delivery.attempts(),
                        delivery == null ? null : delivery.lastError(),
                        approval == null ? null : approval(approval)),
                new StageViewAttemptInfo(
                        currentAttempt == null ? null : currentAttempt.id(),
                        stage.rowRole(),
                        stage.execution().instanceKey(),
                        stage.execution().instanceIndex(),
                        stage.execution().matrixValuesJson(),
                        stage.execution().aggregateStageRunId(),
                        stage.execution().parentStageRunId()),
                new StageViewRetry(
                        stage.execution().maxAttempts(),
                        stage.currentAttempt(),
                        PipelineRunViewAssembler.millis(stage.nextRetryAt()),
                        stage.execution().lastFailureCode()),
                new StageViewEvaluation(
                        stage.execution().conditionResult(),
                        stage.execution().joinResult(),
                        readMap(stage.execution().outputsJson()),
                        stage.execution().concurrencyKey()),
                new StageViewQueue(
                        stage.execution().queueState(),
                        stage.execution().priority(),
                        PipelineRunViewAssembler.millis(stage.execution().queuedAt()),
                        PipelineRunViewAssembler.millis(stage.execution().queueExpiresAt()),
                        stage.execution().claimToken(),
                        PipelineRunViewAssembler.millis(stage.execution().claimExpiresAt())));
    }

    PipelineGraphNodeView graphNode(
            String id,
            String parentId,
            PipelineStageSnapshot definition,
            PipelineStageRun stage,
            Instant now,
            ViewPipelineUseCase.ChildLinkAccess crossTenant) {
        PipelineStageStatus status = stage == null ? PipelineStageStatus.PENDING : stage.status();
        Long startedAt = PipelineRunViewAssembler.millis(stage == null ? null : stage.startedAt());
        Long endedAt = PipelineRunViewAssembler.millis(stage == null ? null : stage.endedAt());
        Long durationMillis = startedAt == null ? null : (endedAt == null ? now.toEpochMilli() : endedAt) - startedAt;
        String conditionResult = stage == null ? null : stage.execution().conditionResult();
        String joinResult = stage == null ? null : stage.execution().joinResult();
        return new PipelineGraphNodeView(
                new GraphNodeViewIdentity(
                        id, parentId, definition.stageKey(), definition.kind(), definition.positionIndex()),
                statusView(stage, status),
                instanceView(stage, startedAt, endedAt, durationMillis),
                resultView(definition, stage, conditionResult, joinResult, crossTenant));
    }

    private static GraphNodeViewStatus statusView(PipelineStageRun stage, PipelineStageStatus status) {
        return new GraphNodeViewStatus(
                status,
                stage == null ? null : stage.reason(),
                stage == null ? null : stage.errorCode(),
                stage == null ? 0 : stage.currentAttempt(),
                stage == null ? 1 : stage.execution().maxAttempts());
    }

    private static GraphNodeViewInstance instanceView(
            PipelineStageRun stage, Long startedAt, Long endedAt, Long durationMillis) {
        return new GraphNodeViewInstance(
                stage == null ? "" : stage.execution().instanceKey(),
                stage == null ? 0 : stage.execution().instanceIndex(),
                stage == null ? "" : stage.targetKey(),
                stage == null ? "{}" : stage.execution().matrixValuesJson(),
                startedAt,
                endedAt,
                durationMillis);
    }

    private GraphNodeViewResult resultView(
            PipelineStageSnapshot definition,
            PipelineStageRun stage,
            String conditionResult,
            String joinResult,
            ViewPipelineUseCase.ChildLinkAccess crossTenant) {
        String blockingReason = blockingReason(stage, conditionResult, joinResult);
        UUID subRunId = stage == null ? null : stage.execution().subRunId();
        UUID subRunTenantId = null;
        UUID subRunDefinitionId = localSubRunDefinition(definition);
        if (crossTenant != null) {
            if (crossTenant.linkState() == PipelineCrossTenantRunLink.State.FAILED) {
                blockingReason = "SUBPIPELINE_CALLBACK_FAILED";
            }
            boolean readable = crossTenant.readable();
            subRunId = readable ? crossTenant.childRunId() : null;
            subRunTenantId = readable ? crossTenant.childTenantId() : null;
            subRunDefinitionId = readable ? crossTenant.childDefinitionId() : null;
        }
        return new GraphNodeViewResult(
                conditionResult,
                joinResult,
                stage == null ? null : stage.execution().queueState(),
                stage == null ? null : stage.execution().concurrencyKey(),
                subRunId,
                subRunTenantId,
                subRunDefinitionId,
                blockingReason,
                stage == null ? Map.of() : readMap(stage.execution().outputsJson()));
    }

    private static String blockingReason(PipelineStageRun stage, String conditionResult, String joinResult) {
        if (stage == null) {
            return "WAITING_DEPENDENCIES";
        }
        if (stage.reason() != null) {
            return stage.reason();
        }
        if (stage.errorCode() != null) {
            return stage.errorCode();
        }
        if ("FALSE".equals(conditionResult)) {
            return "CONDITION_FALSE";
        }
        if (joinResult != null) {
            return joinResult;
        }
        return stage.execution().queueState() == null
                ? null
                : stage.execution().queueState().name();
    }

    private static UUID localSubRunDefinition(PipelineStageSnapshot definition) {
        if (definition.orchestration().pipeline() == null) {
            return null;
        }
        try {
            return UUID.fromString(definition.orchestration().pipeline().definitionId());
        } catch (IllegalArgumentException _) {
            return null;
        }
    }

    Map<String, Object> readMap(String json) {
        try {
            return mapper.readValue(json, Map.class);
        } catch (RuntimeException _) {
            return Map.of();
        }
    }

    PipelineApprovalView approval(PipelineApproval approval) {
        List<PipelineApprovalVoteView> votes = approvals.votes(approval.tenantId(), approval.id()).stream()
                .map(vote -> new PipelineApprovalVoteView(
                        vote.approverId(),
                        vote.decision().name(),
                        vote.comment(),
                        PipelineRunViewAssembler.millis(vote.decidedAt())))
                .toList();
        return new PipelineApprovalView(
                approval.id(),
                approval.stageRunId(),
                approval.status(),
                PipelineRunViewAssembler.millis(approval.requestedAt()),
                PipelineRunViewAssembler.millis(approval.deadlineAt()),
                approval.approverIds(),
                PipelineRunViewAssembler.millis(approval.decidedAt()),
                approval.decidedBy(),
                approval.comment(),
                votes);
    }
}
