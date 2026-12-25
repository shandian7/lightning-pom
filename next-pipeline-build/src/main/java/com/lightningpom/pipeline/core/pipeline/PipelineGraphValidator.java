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
import com.lightningpom.core.pipeline.PipelineFeatures;
import com.lightningpom.core.pipeline.PipelineFormatUnsupportedException;
import com.lightningpom.core.pipeline.PipelineGrantStore;
import com.lightningpom.core.pipeline.PipelineLimitExceededException;
import com.lightningpom.core.pipeline.PipelineStageKind;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Structural, reference and expression validation for formatVersion=2 definitions. Topology checks live in
 * {@link PipelineGraphTopology}, option checks in {@link PipelineDefinitionOptionsValidator} and per-stage
 * orchestration checks in {@link PipelineStageValidator}.
 */
public final class PipelineGraphValidator {

    public static final int MAX_STAGES = 100;
    public static final int MAX_EDGES = 512;
    public static final int MAX_DEPENDENCIES = 32;
    public static final int MAX_ORCHESTRATION_BYTES = 64 * 1024;
    public static final int MAX_SNAPSHOT_BYTES = 4 * 1024 * 1024;

    private final PipelineFeatures features;
    private final PipelineStageValidator stageValidator;

    public PipelineGraphValidator(
            PipelineValidator references, PipelineDefinitionQueries definitions, PipelineFeatures features) {
        this(references, definitions, null, features);
    }

    public PipelineGraphValidator(
            PipelineValidator references,
            PipelineDefinitionQueries definitions,
            PipelineDefinitionRevisionStore revisions,
            PipelineFeatures features) {
        this(references, definitions, revisions, null, features, Clock.systemUTC());
    }

    public PipelineGraphValidator(
            PipelineValidator references,
            PipelineDefinitionQueries definitions,
            PipelineDefinitionRevisionStore revisions,
            PipelineGrantStore grants,
            PipelineFeatures features,
            Clock clock) {
        this.features = features == null ? PipelineFeatures.disabled() : features;
        Clock effectiveClock = clock == null ? Clock.systemUTC() : clock;
        PipelineSubPipelineCallResolver callResolver =
                new PipelineSubPipelineCallResolver(definitions, revisions, grants, this.features, effectiveClock);
        this.stageValidator = new PipelineStageValidator(references, this.features, callResolver);
    }

    public void validate(TenantId tenant, PipelineDraft draft) {
        validate(tenant, draft, null);
    }

    public void validate(TenantId tenant, PipelineDraft draft, UUID currentDefinitionId) {
        features.requireDefinition(2);
        if (draft == null || draft.options() == null || draft.options().formatVersion() != 2) {
            throw new PipelineFormatUnsupportedException("v2 graph validation requires formatVersion=2");
        }
        PipelineDefinitionOptionsValidator.validate(draft.options());
        List<PipelineDraft.Stage> stages = requireStages(draft);
        Map<String, PipelineDraft.Stage> byKey = PipelineGraphTopology.indexStages(stages);
        validatePipelineBarrier(stages);
        PipelineGraphTopology.validateEdges(byKey);
        List<String> topological = PipelineGraphTopology.topologicalOrder(byKey);
        Map<String, Set<String>> ancestors = PipelineGraphTopology.ancestors(byKey, topological);
        PipelineGraphTopology.validateRootsAndReachability(byKey);
        PipelineGraphTopology.validateFinalizers(byKey);
        Map<String, PipelineExpressionType> parameterTypes =
                PipelineDefinitionOptionsValidator.parameterTypes(draft.options());
        validateStages(tenant, stages, byKey, ancestors, parameterTypes, currentDefinitionId);
    }

    private static List<PipelineDraft.Stage> requireStages(PipelineDraft draft) {
        List<PipelineDraft.Stage> stages = draft.stages();
        if (stages == null || stages.isEmpty()) {
            throw new PipelineGraphInvalidException("a pipeline needs at least one stage");
        }
        if (stages.size() > MAX_STAGES) {
            throw new PipelineLimitExceededException("a v2 pipeline has at most " + MAX_STAGES + " stages");
        }
        return stages;
    }

    private static void validatePipelineBarrier(List<PipelineDraft.Stage> stages) {
        long pipelineBarriers = stages.stream()
                .filter(stage -> stage.kind() == PipelineStageKind.APPROVAL
                        && stage.orchestration().approval() != null
                        && stage.orchestration().approval().scope() == PipelineApprovalPolicy.Scope.PIPELINE)
                .count();
        if (pipelineBarriers > 1) {
            throw new PipelineGraphInvalidException("a pipeline can declare at most one PIPELINE approval barrier");
        }
    }

    private void validateStages(
            TenantId tenant,
            List<PipelineDraft.Stage> stages,
            Map<String, PipelineDraft.Stage> byKey,
            Map<String, Set<String>> ancestors,
            Map<String, PipelineExpressionType> parameterTypes,
            UUID currentDefinitionId) {
        int snapshotBytes = 256;
        Set<String> runOutputNames = new HashSet<>();
        for (PipelineDraft.Stage stage : stages) {
            snapshotBytes += snapshotBytes(stage);
            stageValidator.validateStage(tenant, stage, byKey, ancestors, parameterTypes, currentDefinitionId);
            validateRunOutputs(stage, runOutputNames);
        }
        if (snapshotBytes > MAX_SNAPSHOT_BYTES) {
            throw new PipelineLimitExceededException("definition snapshot exceeds 4 MiB");
        }
    }

    private static int snapshotBytes(PipelineDraft.Stage stage) {
        int bytes = 0;
        bytes += stage.configJson() == null ? 0 : stage.configJson().getBytes(StandardCharsets.UTF_8).length;
        bytes += PipelineJson.writeDependencies(stage.dependsOn()).getBytes(StandardCharsets.UTF_8).length;
        bytes += PipelineJson.writeStageOrchestration(stage.orchestration()).getBytes(StandardCharsets.UTF_8).length;
        return bytes;
    }

    private static void validateRunOutputs(PipelineDraft.Stage stage, Set<String> runOutputNames) {
        for (PipelineOutput output : stage.orchestration().outputs()) {
            if (!runOutputNames.add(output.name())) {
                throw new PipelineGraphInvalidException("run output names must be unique: " + output.name());
            }
        }
    }
}
