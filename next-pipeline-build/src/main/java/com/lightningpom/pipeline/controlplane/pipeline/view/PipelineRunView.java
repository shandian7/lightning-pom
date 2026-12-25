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
import com.lightningpom.core.pipeline.PipelineRunStatus;
import com.lightningpom.core.pipeline.PipelineTriggerSource;
import com.lightningpom.pipeline.controlplane.api.groups.PipelineRunViewGroups.RunViewDefinition;
import com.lightningpom.pipeline.controlplane.api.groups.PipelineRunViewGroups.RunViewIdentity;
import com.lightningpom.pipeline.controlplane.api.groups.PipelineRunViewGroups.RunViewLifecycle;
import com.lightningpom.pipeline.controlplane.api.groups.PipelineRunViewGroups.RunViewLineage;
import com.lightningpom.pipeline.controlplane.api.groups.PipelineRunViewGroups.RunViewPayloads;
import com.lightningpom.pipeline.controlplane.api.groups.PipelineRunViewGroups.RunViewQueue;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineExecutionMode;
import com.lightningpom.pipeline.core.pipeline.PipelineQueueState;
import java.util.Map;
import java.util.UUID;

@SuppressWarnings("PMD.ExcessiveParameterList")
public record PipelineRunView(
        @JsonUnwrapped RunViewIdentity identity,
        @JsonUnwrapped RunViewLifecycle lifecycle,
        @JsonUnwrapped RunViewDefinition definition,
        @JsonUnwrapped RunViewQueue queue,
        @JsonUnwrapped RunViewLineage lineage,
        @JsonUnwrapped RunViewPayloads payloads) {
    public PipelineRunView(
            UUID id,
            UUID definitionId,
            int definitionVersion,
            long runNo,
            PipelineRunStatus status,
            PipelineTriggerSource triggerSource,
            String triggeredBy,
            UUID rerunOf,
            Long cancelRequestedAtEpochMillis,
            Long startedAtEpochMillis,
            Long endedAtEpochMillis,
            String errorCode,
            String errorMessage,
            PipelineDefinitionSnapshot definitionSnapshot,
            int formatVersion,
            Integer definitionRevision,
            PipelineExecutionMode executionMode,
            Integer activeSlot,
            String concurrencyKey,
            PipelineQueueState queueState,
            Long queuedAtEpochMillis,
            Long queueExpiresAtEpochMillis,
            UUID parentRunId,
            UUID rootRunId,
            UUID parentStageRunId,
            int callDepth,
            int chainDepth,
            Map<String, Object> parameters,
            Map<String, Object> outputs) {
        this(
                new RunViewIdentity(id, definitionId, definitionVersion, runNo, status),
                new RunViewLifecycle(
                        triggerSource,
                        triggeredBy,
                        rerunOf,
                        cancelRequestedAtEpochMillis,
                        startedAtEpochMillis,
                        endedAtEpochMillis,
                        errorCode,
                        errorMessage),
                new RunViewDefinition(definitionSnapshot, formatVersion, definitionRevision, executionMode, activeSlot),
                new RunViewQueue(concurrencyKey, queueState, queuedAtEpochMillis, queueExpiresAtEpochMillis),
                new RunViewLineage(parentRunId, rootRunId, parentStageRunId, callDepth, chainDepth),
                new RunViewPayloads(parameters, outputs));
    }

    public UUID id() {
        return identity.id();
    }

    public UUID definitionId() {
        return identity.definitionId();
    }

    public int definitionVersion() {
        return identity.definitionVersion();
    }

    public long runNo() {
        return identity.runNo();
    }

    public PipelineRunStatus status() {
        return identity.status();
    }

    public PipelineTriggerSource triggerSource() {
        return lifecycle.triggerSource();
    }

    public String triggeredBy() {
        return lifecycle.triggeredBy();
    }

    public UUID rerunOf() {
        return lifecycle.rerunOf();
    }

    public Long cancelRequestedAtEpochMillis() {
        return lifecycle.cancelRequestedAtEpochMillis();
    }

    public Long startedAtEpochMillis() {
        return lifecycle.startedAtEpochMillis();
    }

    public Long endedAtEpochMillis() {
        return lifecycle.endedAtEpochMillis();
    }

    public String errorCode() {
        return lifecycle.errorCode();
    }

    public String errorMessage() {
        return lifecycle.errorMessage();
    }

    public PipelineDefinitionSnapshot definitionSnapshot() {
        return definition.definitionSnapshot();
    }

    public int formatVersion() {
        return definition.formatVersion();
    }

    public Integer definitionRevision() {
        return definition.definitionRevision();
    }

    public PipelineExecutionMode executionMode() {
        return definition.executionMode();
    }

    public Integer activeSlot() {
        return definition.activeSlot();
    }

    public String concurrencyKey() {
        return queue.concurrencyKey();
    }

    public PipelineQueueState queueState() {
        return queue.queueState();
    }

    public Long queuedAtEpochMillis() {
        return queue.queuedAtEpochMillis();
    }

    public Long queueExpiresAtEpochMillis() {
        return queue.queueExpiresAtEpochMillis();
    }

    public UUID parentRunId() {
        return lineage.parentRunId();
    }

    public UUID rootRunId() {
        return lineage.rootRunId();
    }

    public UUID parentStageRunId() {
        return lineage.parentStageRunId();
    }

    public int callDepth() {
        return lineage.callDepth();
    }

    public int chainDepth() {
        return lineage.chainDepth();
    }

    public Map<String, Object> parameters() {
        return payloads.parameters();
    }

    public Map<String, Object> outputs() {
        return payloads.outputs();
    }
}
