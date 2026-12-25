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
 * V2 lineage, frozen parameters, admission and execution metadata for one run.
 *
 * <p>The 17 flat components are grouped into lineage, payloads, admission and format; old accessors delegate.
 */
@SuppressWarnings("PMD.ExcessiveParameterList")
public record PipelineRunExecution(
        RunLineage lineage, RunPayloads payloads, RunAdmissionInfo admission, RunFormat format) {

    public PipelineRunExecution {
        Objects.requireNonNull(lineage, "lineage");
        Objects.requireNonNull(payloads, "payloads");
        Objects.requireNonNull(admission, "admission");
        Objects.requireNonNull(format, "format");
        payloads = new RunPayloads(
                payloads.parametersJson() == null ? "{}" : payloads.parametersJson(),
                payloads.outputsJson() == null ? "{}" : payloads.outputsJson(),
                payloads.concurrencyKey());
        admission = new RunAdmissionInfo(
                admission.queueState() == null ? PipelineQueueState.WAITING : admission.queueState(),
                admission.priority() < 0 || admission.priority() > 9 ? 5 : admission.priority(),
                admission.queuedAt(),
                admission.queueExpiresAt(),
                admission.chainEnqueuedAt());
        format = new RunFormat(
                format.definitionFormatVersion() == 0 ? 1 : format.definitionFormatVersion(),
                format.executionMode() == null ? PipelineExecutionMode.EXECUTE : format.executionMode());
        if (format.definitionFormatVersion() == 2) {
            Objects.requireNonNull(payloads.concurrencyKey(), "concurrencyKey");
        }
    }

    public PipelineRunExecution(
            UUID parentRunId,
            UUID rootRunId,
            UUID parentStageRunId,
            int callDepth,
            int chainDepth,
            UUID chainTriggerId,
            String parametersJson,
            String outputsJson,
            String concurrencyKey,
            PipelineQueueState queueState,
            int priority,
            Instant queuedAt,
            Instant queueExpiresAt,
            Instant chainEnqueuedAt,
            Integer definitionRevision,
            int definitionFormatVersion,
            PipelineExecutionMode executionMode) {
        this(
                new RunLineage(
                        parentRunId,
                        rootRunId,
                        parentStageRunId,
                        callDepth,
                        chainDepth,
                        chainTriggerId,
                        definitionRevision),
                new RunPayloads(parametersJson, outputsJson, concurrencyKey),
                new RunAdmissionInfo(queueState, priority, queuedAt, queueExpiresAt, chainEnqueuedAt),
                new RunFormat(definitionFormatVersion, executionMode));
    }

    public static PipelineRunExecution v1Defaults() {
        return new PipelineRunExecution(
                new RunLineage(null, null, null, 0, 0, null, null),
                new RunPayloads("{}", "{}", null),
                new RunAdmissionInfo(PipelineQueueState.WAITING, 5, null, null, null),
                new RunFormat(1, PipelineExecutionMode.EXECUTE));
    }

    public static PipelineRunExecution v2(
            String concurrencyKey,
            String parametersJson,
            PipelineQueueState queueState,
            int priority,
            Instant queuedAt,
            Instant queueExpiresAt) {
        return new PipelineRunExecution(
                new RunLineage(null, null, null, 0, 0, null, null),
                new RunPayloads(parametersJson, "{}", concurrencyKey),
                new RunAdmissionInfo(queueState, priority, queuedAt, queueExpiresAt, null),
                new RunFormat(2, PipelineExecutionMode.EXECUTE));
    }

    public PipelineRunExecution withExecutionMode(PipelineExecutionMode executionMode) {
        return new PipelineRunExecution(
                lineage, payloads, admission, new RunFormat(format.definitionFormatVersion(), executionMode));
    }

    public PipelineRunExecution withDefinitionRevision(Integer definitionRevision) {
        return new PipelineRunExecution(
                new RunLineage(
                        lineage.parentRunId(),
                        lineage.rootRunId(),
                        lineage.parentStageRunId(),
                        lineage.callDepth(),
                        lineage.chainDepth(),
                        lineage.chainTriggerId(),
                        definitionRevision),
                payloads,
                admission,
                format);
    }

    public PipelineRunExecution withRootRunId(UUID rootRunId) {
        return new PipelineRunExecution(
                new RunLineage(
                        lineage.parentRunId(),
                        rootRunId,
                        lineage.parentStageRunId(),
                        lineage.callDepth(),
                        lineage.chainDepth(),
                        lineage.chainTriggerId(),
                        lineage.definitionRevision()),
                payloads,
                admission,
                format);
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

    public UUID chainTriggerId() {
        return lineage.chainTriggerId();
    }

    public Integer definitionRevision() {
        return lineage.definitionRevision();
    }

    public String parametersJson() {
        return payloads.parametersJson();
    }

    public String outputsJson() {
        return payloads.outputsJson();
    }

    public String concurrencyKey() {
        return payloads.concurrencyKey();
    }

    public PipelineQueueState queueState() {
        return admission.queueState();
    }

    public int priority() {
        return admission.priority();
    }

    public Instant queuedAt() {
        return admission.queuedAt();
    }

    public Instant queueExpiresAt() {
        return admission.queueExpiresAt();
    }

    public Instant chainEnqueuedAt() {
        return admission.chainEnqueuedAt();
    }

    public int definitionFormatVersion() {
        return format.definitionFormatVersion();
    }

    public PipelineExecutionMode executionMode() {
        return format.executionMode();
    }
}
