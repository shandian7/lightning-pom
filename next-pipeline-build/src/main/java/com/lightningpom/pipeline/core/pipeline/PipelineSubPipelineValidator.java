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
import com.lightningpom.core.pipeline.PipelineDagDisabledException;
import com.lightningpom.core.pipeline.PipelineFeatures;
import com.lightningpom.core.pipeline.PipelineLimitExceededException;
import com.lightningpom.core.pipeline.PipelineParameter;
import com.lightningpom.core.pipeline.PipelineSubPipeline;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/** Validates sub-pipeline calls, their call graph and their parameter/output mappings. */
final class PipelineSubPipelineValidator {

    private final PipelineFeatures features;
    private final PipelineSubPipelineCallResolver callResolver;
    private final PipelineStageExpressions expressions;

    PipelineSubPipelineValidator(
            PipelineFeatures features,
            PipelineSubPipelineCallResolver callResolver,
            PipelineStageExpressions expressions) {
        this.features = features;
        this.callResolver = callResolver;
        this.expressions = expressions;
    }

    void validateSubPipeline(
            TenantId tenant,
            PipelineDraft.Stage stage,
            PipelineSubPipeline pipeline,
            UUID currentDefinitionId,
            Map<String, PipelineDraft.Stage> byKey,
            Map<String, Set<String>> ancestors,
            Map<String, PipelineExpressionType> parameterTypes) {
        if (pipeline == null) {
            return;
        }
        if (!features.subpipelines()) {
            throw new PipelineDagDisabledException("sub-pipelines are disabled");
        }
        UUID targetId = parseDefinitionId(pipeline);
        if (currentDefinitionId != null && currentDefinitionId.equals(targetId)) {
            throw new PipelineGraphInvalidException("sub-pipeline call graph contains a cycle");
        }
        Set<DefinitionRef> path = new HashSet<>();
        if (currentDefinitionId != null) {
            path.add(new DefinitionRef(tenant.value(), currentDefinitionId));
        }
        PipelineDefinitionSnapshot target =
                validateSubPipelineGraph(tenant, currentDefinitionId, targetId, pipeline.version(), path, 1);
        validateSubPipelineMappings(stage, pipeline, target, byKey, ancestors.get(stage.stageKey()), parameterTypes);
    }

    private PipelineDefinitionSnapshot validateSubPipelineGraph(
            TenantId tenant,
            UUID currentDefinitionId,
            UUID targetId,
            Long version,
            Set<DefinitionRef> path,
            int depth) {
        if (depth > 8) {
            throw new PipelineLimitExceededException("sub-pipeline call depth exceeds 8");
        }
        PipelineSubPipelineCallResolver.ResolvedCall resolved =
                callResolver.resolve(tenant, currentDefinitionId, targetId, version);
        DefinitionRef targetRef = new DefinitionRef(resolved.tenant().value(), targetId);
        if (!path.add(targetRef)) {
            throw new PipelineGraphInvalidException("sub-pipeline call graph contains a cycle");
        }
        try {
            PipelineDefinitionSnapshot target = resolved.snapshot();
            for (PipelineStageSnapshot stage : target.stages()) {
                PipelineSubPipeline child = stage.orchestration().pipeline();
                if (child != null) {
                    UUID childId = parseDefinitionId(child);
                    validateSubPipelineGraph(resolved.tenant(), targetId, childId, child.version(), path, depth + 1);
                }
            }
            return target;
        } finally {
            path.remove(targetRef);
        }
    }

    private static UUID parseDefinitionId(PipelineSubPipeline pipeline) {
        try {
            return UUID.fromString(pipeline.definitionId());
        } catch (IllegalArgumentException _) {
            throw new PipelineGraphInvalidException("sub-pipeline definitionId must be a UUID");
        }
    }

    private record DefinitionRef(UUID tenantId, UUID definitionId) {}

    private void validateSubPipelineMappings(
            PipelineDraft.Stage stage,
            PipelineSubPipeline pipeline,
            PipelineDefinitionSnapshot target,
            Map<String, PipelineDraft.Stage> byKey,
            Set<String> ancestors,
            Map<String, PipelineExpressionType> parentParameterTypes) {
        if (!features.conditions()) {
            throw new PipelineDagDisabledException("pipeline conditions are disabled");
        }
        if (pipeline.parameters().size() > PipelineGraphLimits.MAX_PARAMETERS
                || pipeline.outputMapping().size() > PipelineGraphLimits.MAX_OUTPUTS
                || pipeline.artifactMapping().size() > PipelineGraphLimits.MAX_OUTPUTS) {
            throw new PipelineLimitExceededException("sub-pipeline mapping exceeds its entry limit");
        }
        Map<String, PipelineExpressionType> childParameterTypes =
                PipelineDefinitionOptionsValidator.parameterTypes(target.options());
        PipelineExpressionScope parentScope = expressions.scope(
                byKey,
                ancestors,
                parentParameterTypes,
                stage.orchestration().matrix() != null,
                stage.orchestration().repeat() != null);
        for (Map.Entry<String, String> mapping : pipeline.parameters().entrySet()) {
            if (!childParameterTypes.containsKey(mapping.getKey())) {
                throw new PipelineGraphInvalidException(
                        "sub-pipeline mapping names an unknown parameter: " + mapping.getKey());
            }
            PipelineExpressionCompiler.compileMapping(mapping.getValue(), parentScope);
        }
        validateRequiredChildParameters(target, pipeline);
        Set<String> parentOutputs = stage.orchestration().outputs().stream()
                .map(PipelineOutput::name)
                .collect(Collectors.toSet());
        PipelineExpressionScope childScope = new PipelineExpressionScope(childParameterTypes, Map.of(), false, false);
        validateOutputMappings(pipeline, parentOutputs, childScope);
    }

    private static void validateRequiredChildParameters(
            PipelineDefinitionSnapshot target, PipelineSubPipeline pipeline) {
        for (PipelineParameter parameter : target.options().parameters()) {
            if (parameter.required()
                    && parameter.defaultValue() == null
                    && !pipeline.parameters().containsKey(parameter.name())) {
                throw new PipelineGraphInvalidException("sub-pipeline parameter is required: " + parameter.name());
            }
        }
    }

    private static void validateOutputMappings(
            PipelineSubPipeline pipeline, Set<String> parentOutputs, PipelineExpressionScope childScope) {
        for (Map.Entry<String, String> mapping : pipeline.outputMapping().entrySet()) {
            if (!parentOutputs.contains(mapping.getKey())) {
                throw new PipelineGraphInvalidException(
                        "sub-pipeline output mapping names an undeclared output: " + mapping.getKey());
            }
            PipelineExpressionCompiler.compileMapping(mapping.getValue(), childScope);
        }
        for (String expression : pipeline.artifactMapping().values()) {
            PipelineExpressionCompiler.compileMapping(expression, childScope);
        }
    }
}
