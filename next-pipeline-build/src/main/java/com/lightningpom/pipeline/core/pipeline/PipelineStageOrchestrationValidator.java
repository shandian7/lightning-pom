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

import com.lightningpom.core.pipeline.PipelineDagDisabledException;
import com.lightningpom.core.pipeline.PipelineDependency;
import com.lightningpom.core.pipeline.PipelineFeatures;
import com.lightningpom.core.pipeline.PipelineLimitExceededException;
import com.lightningpom.core.pipeline.PipelineReleaseTargetConfig;
import com.lightningpom.core.pipeline.PipelineRetry;
import com.lightningpom.core.pipeline.PipelineStageKind;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Validates retry, expression, matrix and repeat orchestration settings of a single stage. */
final class PipelineStageOrchestrationValidator {

    private final PipelineFeatures features;
    private final PipelineStageExpressions expressions;

    PipelineStageOrchestrationValidator(PipelineFeatures features, PipelineStageExpressions expressions) {
        this.features = features;
        this.expressions = expressions;
    }

    void validateRetry(
            PipelineDraft.Stage stage,
            PipelineRetry retry,
            Map<String, PipelineDraft.Stage> byKey,
            Map<String, Set<String>> ancestors,
            Map<String, PipelineExpressionType> parameterTypes) {
        if (retry == null) {
            return;
        }
        if (stage.kind() == PipelineStageKind.APPROVAL || stage.kind() == PipelineStageKind.NOTIFY) {
            throw new PipelineGraphInvalidException("APPROVAL and NOTIFY do not support stage retry");
        }
        if (retry.maxAttempts() < 1 || retry.maxAttempts() > 10) {
            throw new PipelineLimitExceededException("retry.maxAttempts must be between 1 and 10");
        }
        validateReleaseRetry(stage, retry);
        if (retry.initialDelaySeconds() < 0
                || retry.maxDelaySeconds() < retry.initialDelaySeconds()
                || retry.maxDelaySeconds() > 86400
                || retry.retryOn().isEmpty()) {
            throw new PipelineGraphInvalidException("retry backoff or retryOn is invalid");
        }
        if (retry.retryIf() != null) {
            Set<String> allowed = new HashSet<>(ancestors.get(stage.stageKey()));
            allowed.add(stage.stageKey());
            PipelineExpressionType type = expressions.compile(
                    retry.retryIf(),
                    byKey,
                    allowed,
                    parameterTypes,
                    stage.orchestration().matrix() != null,
                    stage.orchestration().repeat() != null);
            PipelineStageExpressions.requireBoolean(retry.retryIf(), type);
        }
    }

    private static void validateReleaseRetry(PipelineDraft.Stage stage, PipelineRetry retry) {
        if (stage.kind() == PipelineStageKind.RELEASE && retry.maxAttempts() > 1) {
            // A retry re-publishes the same files. That is only safe when every target explicitly allows
            // replacement; an append-only or fail-if-present target would make the second attempt differ.
            boolean idempotent = stage.config() != null
                    && !stage.config().targets().isEmpty()
                    && stage.config().targets().stream().allMatch(PipelineReleaseTargetConfig::replaceExisting);
            if (!idempotent) {
                throw new PipelineGraphInvalidException(
                        "RELEASE retry requires every target to declare replaceExisting=true");
            }
        }
    }

    void validateExpressions(
            PipelineDraft.Stage stage,
            Map<String, PipelineDraft.Stage> byKey,
            Map<String, Set<String>> ancestors,
            Map<String, PipelineExpressionType> parameterTypes) {
        boolean hasExpression = stage.orchestration().when() != null
                || stage.dependsOn().stream()
                        .anyMatch(
                                dependency -> !PipelineGraphLimits.EDGE_TERMINAL_STATUSES.contains(dependency.when()));
        if (hasExpression && !features.conditions()) {
            throw new PipelineDagDisabledException("pipeline conditions are disabled");
        }
        if (stage.orchestration().when() != null) {
            PipelineExpressionType type = expressions.compile(
                    stage.orchestration().when(), byKey, ancestors.get(stage.stageKey()), parameterTypes, false, false);
            PipelineStageExpressions.requireBoolean(stage.orchestration().when(), type);
        }
        for (PipelineDependency dependency : stage.dependsOn()) {
            if (PipelineGraphLimits.EDGE_TERMINAL_STATUSES.contains(dependency.when())) {
                continue;
            }
            Set<String> allowed = new HashSet<>(ancestors.get(dependency.stageKey()));
            allowed.add(dependency.stageKey());
            PipelineExpressionType type =
                    expressions.compile(dependency.when(), byKey, allowed, parameterTypes, false, false);
            PipelineStageExpressions.requireBoolean(dependency.when(), type);
        }
    }

    void validateMatrix(
            PipelineDraft.Stage stage,
            PipelineMatrix matrix,
            Map<String, PipelineDraft.Stage> byKey,
            Map<String, Set<String>> ancestors,
            Map<String, PipelineExpressionType> parameterTypes) {
        if (matrix == null) {
            return;
        }
        if (!features.matrix()) {
            throw new PipelineDagDisabledException("pipeline matrices are disabled");
        }
        if (stage.kind() == PipelineStageKind.APPROVAL || matrix.axes().isEmpty()) {
            throw new PipelineGraphInvalidException("matrix needs axes and cannot be used by APPROVAL");
        }
        if (matrix.maxInstances() < 1 || matrix.maxInstances() > 100) {
            throw new PipelineLimitExceededException("matrix.maxInstances must be between 1 and 100");
        }
        long literalInstances = 1;
        for (Map.Entry<String, Object> axis : matrix.axes().entrySet()) {
            literalInstances =
                    literalInstances * validateMatrixAxis(matrix, axis, stage, byKey, ancestors, parameterTypes);
            if (literalInstances > matrix.maxInstances()) {
                throw new PipelineLimitExceededException("matrix expansion exceeds maxInstances");
            }
        }
        validateMatrixFailurePolicy(matrix, literalInstances);
    }

    private long validateMatrixAxis(
            PipelineMatrix matrix,
            Map.Entry<String, Object> axis,
            PipelineDraft.Stage stage,
            Map<String, PipelineDraft.Stage> byKey,
            Map<String, Set<String>> ancestors,
            Map<String, PipelineExpressionType> parameterTypes) {
        if (axis.getValue() instanceof List<?> values) {
            if (values.isEmpty() || values.size() > 100) {
                throw new PipelineLimitExceededException("matrix axis lists need 1 to 100 values");
            }
            return values.size();
        }
        if (axis.getValue() instanceof String expression) {
            PipelineExpressionType type = expressions.compile(
                    expression, byKey, ancestors.get(stage.stageKey()), parameterTypes, false, false);
            if (!Set.of(PipelineExpressionType.LIST, PipelineExpressionType.JSON, PipelineExpressionType.ANY)
                    .contains(type)) {
                throw new PipelineConditionInvalidException("matrix axis expression must return a list");
            }
            return matrix.maxInstances();
        }
        throw new PipelineGraphInvalidException("matrix axis values must be lists or expressions");
    }

    private static void validateMatrixFailurePolicy(PipelineMatrix matrix, long literalInstances) {
        if (literalInstances + matrix.include().size() > matrix.maxInstances()) {
            throw new PipelineLimitExceededException("matrix include entries exceed maxInstances");
        }
        if (matrix.failureMode() == PipelineMatrix.FailureMode.QUORUM
                && (matrix.quorum() == null || matrix.quorum() < 1 || matrix.quorum() > matrix.maxInstances())) {
            throw new PipelineGraphInvalidException("matrix QUORUM is invalid");
        }
        if (matrix.failureMode() != PipelineMatrix.FailureMode.QUORUM && matrix.quorum() != null) {
            throw new PipelineGraphInvalidException("matrix quorum is only valid for QUORUM failure mode");
        }
        if (matrix.maxFailures() != null && matrix.maxFailures() < 1) {
            throw new PipelineGraphInvalidException("matrix.maxFailures must be positive");
        }
    }

    void validateRepeat(
            PipelineDraft.Stage stage,
            PipelineRepeat repeat,
            Map<String, PipelineDraft.Stage> byKey,
            Map<String, Set<String>> ancestors,
            Map<String, PipelineExpressionType> parameterTypes) {
        if (repeat == null) {
            return;
        }
        if (!features.loops()) {
            throw new PipelineDagDisabledException("pipeline loops are disabled");
        }
        if (stage.kind() == PipelineStageKind.APPROVAL) {
            throw new PipelineGraphInvalidException("APPROVAL cannot be repeated");
        }
        if (repeat.maxIterations() < 1
                || repeat.maxIterations() > 100
                || repeat.maxParallel() < 1
                || repeat.maxParallel() > 8) {
            throw new PipelineLimitExceededException("repeat iteration or parallelism limit is invalid");
        }
        if (repeat.mode() == PipelineRepeat.Mode.WHILE && repeat.maxParallel() != 1) {
            throw new PipelineGraphInvalidException("WHILE repeat requires maxParallel=1");
        }
        Set<String> allowed = ancestors.get(stage.stageKey());
        String condition = repeat.mode() == PipelineRepeat.Mode.FOR_EACH ? repeat.items() : repeat.when();
        if (condition == null || condition.isBlank()) {
            throw new PipelineGraphInvalidException("repeat requires items or a WHILE condition");
        }
        PipelineExpressionType type = expressions.compile(condition, byKey, allowed, parameterTypes, false, true);
        if (repeat.mode() == PipelineRepeat.Mode.WHILE) {
            PipelineStageExpressions.requireBoolean(condition, type);
        } else if (!Set.of(PipelineExpressionType.LIST, PipelineExpressionType.JSON, PipelineExpressionType.ANY)
                .contains(type)) {
            throw new PipelineConditionInvalidException("FOR_EACH items must be a list");
        }
        validateRepeatBreak(repeat, byKey, allowed, parameterTypes);
    }

    private void validateRepeatBreak(
            PipelineRepeat repeat,
            Map<String, PipelineDraft.Stage> byKey,
            Set<String> allowed,
            Map<String, PipelineExpressionType> parameterTypes) {
        if (repeat.breakWhen() != null) {
            PipelineExpressionType breakType =
                    expressions.compile(repeat.breakWhen(), byKey, allowed, parameterTypes, false, true);
            PipelineStageExpressions.requireBoolean(repeat.breakWhen(), breakType);
        }
        if (repeat.failureMode() == PipelineMatrix.FailureMode.QUORUM
                && (repeat.maxFailures() == null || repeat.maxFailures() < 1)) {
            throw new PipelineGraphInvalidException("repeat QUORUM requires maxFailures");
        }
    }
}
