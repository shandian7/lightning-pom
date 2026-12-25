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

import com.lightningpom.core.TenantId;
import com.lightningpom.core.pipeline.PipelineApprovalPolicy;
import com.lightningpom.core.pipeline.PipelineDagDisabledException;
import com.lightningpom.core.pipeline.PipelineDependency;
import com.lightningpom.core.pipeline.PipelineFeatures;
import com.lightningpom.core.pipeline.PipelineJoin;
import com.lightningpom.core.pipeline.PipelineLimitExceededException;
import com.lightningpom.core.pipeline.PipelineParameter;
import com.lightningpom.core.pipeline.PipelineStageKind;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Validates one stage's kind fields, approvals, joins, outputs and orchestration entry points. */
final class PipelineStageValidator {

    private final PipelineValidator references;
    private final PipelineFeatures features;
    private final PipelineStageExpressions expressions;
    private final PipelineStageOrchestrationValidator orchestration;
    private final PipelineSubPipelineValidator subPipelines;

    PipelineStageValidator(
            PipelineValidator references, PipelineFeatures features, PipelineSubPipelineCallResolver callResolver) {
        this.references = references;
        this.features = features;
        this.expressions = new PipelineStageExpressions(features);
        this.orchestration = new PipelineStageOrchestrationValidator(features, expressions);
        this.subPipelines = new PipelineSubPipelineValidator(features, callResolver, expressions);
    }

    void validateStage(
            TenantId tenant,
            PipelineDraft.Stage stage,
            Map<String, PipelineDraft.Stage> byKey,
            Map<String, Set<String>> ancestors,
            Map<String, PipelineExpressionType> parameterTypes,
            UUID currentDefinitionId) {
        if (stage.timeoutSeconds() < 1 || stage.timeoutSeconds() > 86400) {
            throw new PipelineLimitExceededException("v2 stage timeoutSeconds must be between 1 and 86400");
        }
        PipelineStageSnapshot snapshot = snapshot(stage);
        references.validateKindFields(stage.kind(), stage.config());
        Map<String, PipelineStageSnapshot> direct = new HashMap<>();
        for (PipelineDependency dependency : stage.dependsOn()) {
            direct.put(dependency.stageKey(), snapshot(byKey.get(dependency.stageKey())));
        }
        if (stage.kind() == PipelineStageKind.APPROVAL) {
            validateApproval(stage);
        } else if (stage.kind() != PipelineStageKind.PIPELINE) {
            references.validateConfig(tenant, snapshot, direct);
        }
        validateReleaseDependencies(stage, byKey);
        PipelineStageOrchestration orchestrationConfig = stage.orchestration();
        validateJoin(stage, orchestrationConfig.join(), ancestors);
        orchestration.validateRetry(stage, orchestrationConfig.retry(), byKey, ancestors, parameterTypes);
        orchestration.validateExpressions(stage, byKey, ancestors, parameterTypes);
        orchestration.validateMatrix(stage, orchestrationConfig.matrix(), byKey, ancestors, parameterTypes);
        orchestration.validateRepeat(stage, orchestrationConfig.repeat(), byKey, ancestors, parameterTypes);
        validateMatrixRepeatCombination(stage, orchestrationConfig);
        subPipelines.validateSubPipeline(
                tenant, stage, orchestrationConfig.pipeline(), currentDefinitionId, byKey, ancestors, parameterTypes);
        validateOutputs(stage, orchestrationConfig.outputs());
        validateConcurrencyKey(orchestrationConfig.concurrencyKey());
        validateKindOrchestration(stage, orchestrationConfig);
        int orchestrationBytes =
                PipelineJson.writeStageOrchestration(orchestrationConfig).getBytes(StandardCharsets.UTF_8).length;
        if (orchestrationBytes > PipelineGraphValidator.MAX_ORCHESTRATION_BYTES) {
            throw new PipelineLimitExceededException("stage orchestration exceeds 64 KiB");
        }
    }

    private static void validateMatrixRepeatCombination(
            PipelineDraft.Stage stage, PipelineStageOrchestration orchestration) {
        if (orchestration.matrix() != null
                && orchestration.repeat() != null
                && stage.kind() != PipelineStageKind.SCRIPT
                && stage.kind() != PipelineStageKind.PIPELINE) {
            throw new PipelineGraphInvalidException("matrix and repeat can only be combined on SCRIPT or PIPELINE");
        }
    }

    private static void validateConcurrencyKey(String concurrencyKey) {
        if (concurrencyKey != null && (concurrencyKey.isBlank() || concurrencyKey.length() > 128)) {
            throw new PipelineGraphInvalidException("concurrencyKey must be 1 to 128 characters");
        }
    }

    private static void validateKindOrchestration(PipelineDraft.Stage stage, PipelineStageOrchestration orchestration) {
        if (stage.kind() == PipelineStageKind.APPROVAL && orchestration.approval() == null) {
            throw new PipelineGraphInvalidException("APPROVAL requires an approval policy");
        }
        if (stage.kind() != PipelineStageKind.APPROVAL && orchestration.approval() != null) {
            throw new PipelineGraphInvalidException("only APPROVAL stages can declare an approval policy");
        }
        if (stage.kind() == PipelineStageKind.PIPELINE && orchestration.pipeline() == null) {
            throw new PipelineGraphInvalidException("PIPELINE stages require a sub-pipeline declaration");
        }
        if (stage.kind() != PipelineStageKind.PIPELINE && orchestration.pipeline() != null) {
            throw new PipelineGraphInvalidException("only PIPELINE stages can declare a sub-pipeline");
        }
    }

    private void validateReleaseDependencies(PipelineDraft.Stage stage, Map<String, PipelineDraft.Stage> byKey) {
        if (stage.kind() != PipelineStageKind.RELEASE) {
            return;
        }
        Set<String> direct = new HashSet<>();
        stage.dependsOn().forEach(dependency -> direct.add(dependency.stageKey()));
        for (String upstream : stage.config().upstreams()) {
            if (!direct.contains(upstream) || byKey.get(upstream).kind() != PipelineStageKind.BUILD) {
                throw new PipelineGraphInvalidException("RELEASE upstreamStageKeys must be direct BUILD dependencies");
            }
        }
    }

    private void validateApproval(PipelineDraft.Stage stage) {
        PipelineStageConfig config = stage.config();
        if (config.approverIds().isEmpty()
                || config.approverIds().size() > PipelineGraphLimits.MAX_PARAMETERS
                || new HashSet<>(config.approverIds()).size()
                        != config.approverIds().size()
                || config.approvalTimeoutSeconds() == null
                || config.approvalTimeoutSeconds() < 60
                || config.approvalTimeoutSeconds() > 604800
                || !"FAIL".equals(config.approvalTimeoutAction())) {
            throw new PipelineGraphInvalidException("APPROVAL needs 1 to 50 distinct approvers and a valid timeout");
        }
        PipelineApprovalPolicy policy = stage.orchestration().approval();
        if (policy == null
                || policy.quorum() < 1
                || policy.quorum() > config.approverIds().size()
                || !"FAIL".equals(policy.onReject())) {
            throw new PipelineGraphInvalidException("APPROVAL quorum or rejection policy is invalid");
        }
        if ((policy.scope() == PipelineApprovalPolicy.Scope.BRANCH || policy.quorum() > 1) && !features.joins()) {
            throw new PipelineDagDisabledException("BRANCH and quorum approvals are disabled");
        }
    }

    private void validateJoin(PipelineDraft.Stage stage, PipelineJoin join, Map<String, Set<String>> ancestors) {
        if (join == null || !join.declared()) {
            if (hasIndependentUpstreams(stage, ancestors)) {
                throw new PipelineGraphInvalidException(
                        "a stage joining independent branches must declare an explicit join");
            }
            return;
        }
        if (join.mode() == PipelineJoin.Mode.ALL) {
            if (join.quorum() != null || join.cancelRemaining()) {
                throw new PipelineGraphInvalidException("ALL joins cannot declare a quorum or cancelRemaining");
            }
            return;
        }
        if (!features.joins()) {
            throw new PipelineDagDisabledException("ANY/QUORUM joins are disabled");
        }
        if (join.mode() == PipelineJoin.Mode.QUORUM
                && (join.quorum() == null
                        || join.quorum() < 1
                        || join.quorum() > stage.dependsOn().size())) {
            throw new PipelineGraphInvalidException("QUORUM must be between 1 and the dependency count");
        }
    }

    private boolean hasIndependentUpstreams(PipelineDraft.Stage stage, Map<String, Set<String>> ancestors) {
        List<String> upstreams =
                stage.dependsOn().stream().map(PipelineDependency::stageKey).toList();
        for (int i = 0; i < upstreams.size(); i++) {
            for (int j = i + 1; j < upstreams.size(); j++) {
                String left = upstreams.get(i);
                String right = upstreams.get(j);
                if (!ancestors.get(left).contains(right)
                        && !ancestors.get(right).contains(left)) {
                    return true;
                }
            }
        }
        return false;
    }

    private void validateOutputs(PipelineDraft.Stage stage, List<PipelineOutput> outputs) {
        if (outputs.size() > PipelineGraphLimits.MAX_OUTPUTS) {
            throw new PipelineLimitExceededException("a stage has at most 50 outputs");
        }
        Set<String> names = new HashSet<>();
        int bytes = 0;
        for (PipelineOutput output : outputs) {
            validateOutput(stage, output, names);
            bytes += output.name().length() + output.from().length();
            bytes += PipelineJson.writeValue(output.schema()).getBytes(StandardCharsets.UTF_8).length;
        }
        validateRepeatCollect(stage, names);
        if (bytes > 64 * 1024) {
            throw new PipelineLimitExceededException("stage output declarations exceed 64 KiB");
        }
    }

    private static void validateOutput(PipelineDraft.Stage stage, PipelineOutput output, Set<String> names) {
        if (output.name() == null
                || !output.name().matches("[A-Za-z_][A-Za-z0-9_]*")
                || !names.add(output.name())
                || output.from() == null
                || output.from().isBlank()
                || output.from().length() > PipelineExpressionCompiler.MAX_EXPRESSION_BYTES) {
            throw new PipelineGraphInvalidException("stage output name or source is invalid");
        }
        PipelineMatrix.Collect collect = effectiveCollect(stage, output);
        if ((stage.orchestration().matrix() != null || stage.orchestration().repeat() != null)
                && collect != PipelineMatrix.Collect.FIRST
                && output.type() != PipelineParameter.Type.JSON) {
            throw new PipelineGraphInvalidException("LIST/MAP aggregated outputs must use JSON type");
        }
    }

    private static void validateRepeatCollect(PipelineDraft.Stage stage, Set<String> names) {
        PipelineRepeat repeat = stage.orchestration().repeat();
        if (repeat != null && repeat.collect() != null && !repeat.collect().isBlank()) {
            String selected = selectedOutput(repeat.collect());
            if (!names.contains(selected)) {
                throw new PipelineGraphInvalidException("repeat.collect names an undeclared output");
            }
        }
    }

    private static String selectedOutput(String collect) {
        return collect.startsWith("outputs.") ? collect.substring("outputs.".length()) : collect;
    }

    private static PipelineMatrix.Collect effectiveCollect(PipelineDraft.Stage stage, PipelineOutput output) {
        if (output.collect() == PipelineMatrix.Collect.FIRST || output.collect() == PipelineMatrix.Collect.MAP) {
            return output.collect();
        }
        PipelineRepeat repeat = stage.orchestration().repeat();
        if (repeat != null
                && repeat.collect() != null
                && selectedOutput(repeat.collect()).equals(output.name())) {
            return PipelineMatrix.Collect.LIST;
        }
        PipelineMatrix matrix = stage.orchestration().matrix();
        return matrix == null ? PipelineMatrix.Collect.LIST : matrix.collect();
    }

    private static PipelineStageSnapshot snapshot(PipelineDraft.Stage stage) {
        return new PipelineStageSnapshot(
                stage.stageKey(),
                stage.kind(),
                stage.positionIndex(),
                stage.configVersion(),
                stage.config(),
                stage.failurePolicy(),
                stage.runIf(),
                stage.timeoutSeconds(),
                stage.enabled(),
                stage.parallelGroup(),
                stage.dependsOn(),
                stage.orchestration());
    }
}
