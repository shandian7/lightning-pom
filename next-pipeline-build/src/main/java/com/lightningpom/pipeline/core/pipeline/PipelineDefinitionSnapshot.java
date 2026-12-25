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

import com.lightningpom.core.pipeline.PipelineDefinitionOptions;
import java.util.List;
import java.util.Objects;

/** The complete definition frozen into one run; later edits and deletion cannot change it. */
public record PipelineDefinitionSnapshot(
        String name,
        String description,
        boolean enabled,
        int definitionVersion,
        List<PipelineStageSnapshot> stages,
        boolean deliveryFailureAffectsRun,
        PipelineDefinitionOptions options,
        PipelineExecutionMode executionMode) {

    public PipelineDefinitionSnapshot {
        Objects.requireNonNull(name, "name");
        description = description == null ? "" : description;
        stages = stages == null ? List.of() : List.copyOf(stages);
        options = options == null ? PipelineDefinitionOptions.v1Defaults() : options;
        executionMode = executionMode == null ? PipelineExecutionMode.EXECUTE : executionMode;
    }

    public PipelineDefinitionSnapshot(
            String name,
            String description,
            boolean enabled,
            int definitionVersion,
            List<PipelineStageSnapshot> stages,
            boolean deliveryFailureAffectsRun,
            PipelineDefinitionOptions options) {
        this(
                name,
                description,
                enabled,
                definitionVersion,
                stages,
                deliveryFailureAffectsRun,
                options,
                PipelineExecutionMode.EXECUTE);
    }

    public PipelineDefinitionSnapshot(
            String name,
            String description,
            boolean enabled,
            int definitionVersion,
            List<PipelineStageSnapshot> stages,
            boolean deliveryFailureAffectsRun) {
        this(
                name,
                description,
                enabled,
                definitionVersion,
                stages,
                deliveryFailureAffectsRun,
                PipelineDefinitionOptions.v1Defaults());
    }

    public PipelineDefinitionSnapshot(
            String name,
            String description,
            boolean enabled,
            int definitionVersion,
            List<PipelineStageSnapshot> stages) {
        this(name, description, enabled, definitionVersion, stages, false);
    }

    public PipelineDefinitionSnapshot withExecutionMode(PipelineExecutionMode executionMode) {
        return new PipelineDefinitionSnapshot(
                name,
                description,
                enabled,
                definitionVersion,
                stages,
                deliveryFailureAffectsRun,
                options,
                executionMode);
    }

    public static PipelineDefinitionSnapshot of(PipelineDefinition definition) {
        return of(definition, false);
    }

    public static PipelineDefinitionSnapshot of(PipelineDefinition definition, boolean deliveryFailureAffectsRun) {
        return of(definition, deliveryFailureAffectsRun, true);
    }

    public static PipelineDefinitionSnapshot ofAll(PipelineDefinition definition) {
        return of(definition, false, false);
    }

    private static PipelineDefinitionSnapshot of(
            PipelineDefinition definition, boolean deliveryFailureAffectsRun, boolean enabledOnly) {
        return new PipelineDefinitionSnapshot(
                definition.name(),
                definition.description(),
                definition.enabled(),
                definition.definitionVersion(),
                definition.stages().stream()
                        .filter(stage -> !enabledOnly || stage.enabled())
                        .map(stage -> new PipelineStageSnapshot(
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
                                stage.orchestration()))
                        .toList(),
                deliveryFailureAffectsRun,
                definition.options());
    }
}
