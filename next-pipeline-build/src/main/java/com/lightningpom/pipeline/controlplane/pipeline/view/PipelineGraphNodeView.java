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
import com.lightningpom.core.pipeline.PipelineStageKind;
import com.lightningpom.pipeline.controlplane.api.groups.PipelineRunViewGroups.GraphNodeViewIdentity;
import com.lightningpom.pipeline.controlplane.api.groups.PipelineRunViewGroups.GraphNodeViewInstance;
import com.lightningpom.pipeline.controlplane.api.groups.PipelineRunViewGroups.GraphNodeViewResult;
import com.lightningpom.pipeline.controlplane.api.groups.PipelineRunViewGroups.GraphNodeViewStatus;
import com.lightningpom.pipeline.core.pipeline.PipelineQueueState;
import com.lightningpom.pipeline.core.pipeline.PipelineStageStatus;
import java.util.Map;
import java.util.UUID;

@SuppressWarnings("PMD.ExcessiveParameterList")
public record PipelineGraphNodeView(
        @JsonUnwrapped GraphNodeViewIdentity identity,
        @JsonUnwrapped GraphNodeViewStatus statusInfo,
        @JsonUnwrapped GraphNodeViewInstance instance,
        @JsonUnwrapped GraphNodeViewResult result) {
    public PipelineGraphNodeView(
            String id,
            String parentId,
            String stageKey,
            PipelineStageKind kind,
            int positionIndex,
            PipelineStageStatus status,
            String reason,
            String errorCode,
            int currentAttempt,
            int maxAttempts,
            String instanceKey,
            int instanceIndex,
            String targetKey,
            String matrixValuesJson,
            Long startedAtEpochMillis,
            Long endedAtEpochMillis,
            Long durationMillis,
            String conditionResult,
            String joinResult,
            PipelineQueueState queueState,
            String concurrencyKey,
            UUID subRunId,
            UUID subRunTenantId,
            UUID subRunDefinitionId,
            String blockingReason,
            Map<String, Object> outputs) {
        this(
                new GraphNodeViewIdentity(id, parentId, stageKey, kind, positionIndex),
                new GraphNodeViewStatus(status, reason, errorCode, currentAttempt, maxAttempts),
                new GraphNodeViewInstance(
                        instanceKey,
                        instanceIndex,
                        targetKey,
                        matrixValuesJson,
                        startedAtEpochMillis,
                        endedAtEpochMillis,
                        durationMillis),
                new GraphNodeViewResult(
                        conditionResult,
                        joinResult,
                        queueState,
                        concurrencyKey,
                        subRunId,
                        subRunTenantId,
                        subRunDefinitionId,
                        blockingReason,
                        outputs));
    }

    public String id() {
        return identity.id();
    }

    public String parentId() {
        return identity.parentId();
    }

    public String stageKey() {
        return identity.stageKey();
    }

    public PipelineStageKind kind() {
        return identity.kind();
    }

    public int positionIndex() {
        return identity.positionIndex();
    }

    public PipelineStageStatus status() {
        return statusInfo.status();
    }

    public String reason() {
        return statusInfo.reason();
    }

    public String errorCode() {
        return statusInfo.errorCode();
    }

    public int currentAttempt() {
        return statusInfo.currentAttempt();
    }

    public int maxAttempts() {
        return statusInfo.maxAttempts();
    }

    public String instanceKey() {
        return instance.instanceKey();
    }

    public int instanceIndex() {
        return instance.instanceIndex();
    }

    public String targetKey() {
        return instance.targetKey();
    }

    public String matrixValuesJson() {
        return instance.matrixValuesJson();
    }

    public Long startedAtEpochMillis() {
        return instance.startedAtEpochMillis();
    }

    public Long endedAtEpochMillis() {
        return instance.endedAtEpochMillis();
    }

    public Long durationMillis() {
        return instance.durationMillis();
    }

    public String conditionResult() {
        return result.conditionResult();
    }

    public String joinResult() {
        return result.joinResult();
    }

    public PipelineQueueState queueState() {
        return result.queueState();
    }

    public String concurrencyKey() {
        return result.concurrencyKey();
    }

    public UUID subRunId() {
        return result.subRunId();
    }

    public UUID subRunTenantId() {
        return result.subRunTenantId();
    }

    public UUID subRunDefinitionId() {
        return result.subRunDefinitionId();
    }

    public String blockingReason() {
        return result.blockingReason();
    }

    public Map<String, Object> outputs() {
        return result.outputs();
    }
}
