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
 * V2 instance, retry, output and admission metadata for one stage row.
 *
 * <p>The former 21 flat components are grouped into instance, attempt, result and admission plus the
 * attempt count/link data. Old accessor names delegate to the groups and the 21-arg constructor stays.
 */
@SuppressWarnings("PMD.ExcessiveParameterList")
public record PipelineStageExecution(
        ExecutionInstance instance, ExecutionAttempt attempt, ExecutionResult result, ExecutionAdmission admission) {

    public PipelineStageExecution {
        Objects.requireNonNull(instance, "instance");
        Objects.requireNonNull(attempt, "attempt");
        Objects.requireNonNull(result, "result");
        Objects.requireNonNull(admission, "admission");
        instance = new ExecutionInstance(
                instance.instanceKey() == null ? "" : instance.instanceKey(),
                instance.instanceIndex(),
                instance.matrixValuesJson() == null ? "{}" : instance.matrixValuesJson());
        attempt = new ExecutionAttempt(
                attempt.maxAttempts() <= 0 ? 1 : attempt.maxAttempts(),
                attempt.currentAttempt() <= 0 ? 1 : attempt.currentAttempt(),
                attempt.nextRetryAt(),
                attempt.lastFailureCode(),
                attempt.rowRole() == null ? PipelineStageRowRole.ATTEMPT : attempt.rowRole(),
                attempt.aggregateStageRunId(),
                attempt.parentStageRunId(),
                attempt.subRunId());
        result = new ExecutionResult(
                result.conditionResult(),
                result.joinResult(),
                result.outputsJson() == null ? "{}" : result.outputsJson(),
                result.concurrencyKey());
        admission = new ExecutionAdmission(
                admission.queueState() == null ? PipelineQueueState.WAITING : admission.queueState(),
                admission.priority() < 0 || admission.priority() > 9 ? 5 : admission.priority(),
                admission.queuedAt(),
                admission.queueExpiresAt(),
                admission.claimToken(),
                admission.claimExpiresAt());
        if (attempt.rowRole() == PipelineStageRowRole.AGGREGATE) {
            Objects.requireNonNull(instance.instanceKey(), "instanceKey");
        }
    }

    public PipelineStageExecution(
            String instanceKey,
            int instanceIndex,
            String matrixValuesJson,
            int maxAttempts,
            int currentAttempt,
            Instant nextRetryAt,
            String lastFailureCode,
            PipelineStageRowRole rowRole,
            UUID aggregateStageRunId,
            UUID parentStageRunId,
            UUID subRunId,
            String conditionResult,
            String joinResult,
            String outputsJson,
            String concurrencyKey,
            PipelineQueueState queueState,
            int priority,
            Instant queuedAt,
            Instant queueExpiresAt,
            String claimToken,
            Instant claimExpiresAt) {
        this(
                new ExecutionInstance(instanceKey, instanceIndex, matrixValuesJson),
                new ExecutionAttempt(
                        maxAttempts,
                        currentAttempt,
                        nextRetryAt,
                        lastFailureCode,
                        rowRole,
                        aggregateStageRunId,
                        parentStageRunId,
                        subRunId),
                new ExecutionResult(conditionResult, joinResult, outputsJson, concurrencyKey),
                new ExecutionAdmission(queueState, priority, queuedAt, queueExpiresAt, claimToken, claimExpiresAt));
    }

    public static PipelineStageExecution attemptDefaults() {
        return new PipelineStageExecution(
                new ExecutionInstance("", 0, "{}"),
                new ExecutionAttempt(1, 1, null, null, PipelineStageRowRole.ATTEMPT, null, null, null),
                new ExecutionResult(null, null, "{}", null),
                new ExecutionAdmission(PipelineQueueState.WAITING, 5, null, null, null, null));
    }

    public static PipelineStageExecution aggregate(int maxAttempts, String concurrencyKey) {
        return aggregate(maxAttempts, concurrencyKey, "{}");
    }

    public static PipelineStageExecution aggregate(int maxAttempts, String concurrencyKey, String matrixValuesJson) {
        return new PipelineStageExecution(
                new ExecutionInstance("", 0, matrixValuesJson),
                new ExecutionAttempt(maxAttempts, 1, null, null, PipelineStageRowRole.AGGREGATE, null, null, null),
                new ExecutionResult(null, null, "{}", concurrencyKey),
                new ExecutionAdmission(PipelineQueueState.WAITING, 5, null, null, null, null));
    }

    public String instanceKey() {
        return instance.instanceKey();
    }

    public int instanceIndex() {
        return instance.instanceIndex();
    }

    public String matrixValuesJson() {
        return instance.matrixValuesJson();
    }

    public int maxAttempts() {
        return attempt.maxAttempts();
    }

    public int currentAttempt() {
        return attempt.currentAttempt();
    }

    public Instant nextRetryAt() {
        return attempt.nextRetryAt();
    }

    public String lastFailureCode() {
        return attempt.lastFailureCode();
    }

    public PipelineStageRowRole rowRole() {
        return attempt.rowRole();
    }

    public UUID aggregateStageRunId() {
        return attempt.aggregateStageRunId();
    }

    public UUID parentStageRunId() {
        return attempt.parentStageRunId();
    }

    public UUID subRunId() {
        return attempt.subRunId();
    }

    public String conditionResult() {
        return result.conditionResult();
    }

    public String joinResult() {
        return result.joinResult();
    }

    public String outputsJson() {
        return result.outputsJson();
    }

    public String concurrencyKey() {
        return result.concurrencyKey();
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

    public String claimToken() {
        return admission.claimToken();
    }

    public Instant claimExpiresAt() {
        return admission.claimExpiresAt();
    }
}
