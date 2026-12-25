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
import com.lightningpom.core.pipeline.PipelineDependency;
import com.lightningpom.core.pipeline.PipelineFailurePolicy;
import com.lightningpom.core.pipeline.PipelineStageKind;
import java.util.List;

/** Validated input shape for creating or replacing a definition. */
public record PipelineDraft(
        String name, String description, boolean enabled, List<Stage> stages, PipelineDefinitionOptions options) {

    public PipelineDraft {
        stages = stages == null ? List.of() : List.copyOf(stages);
        options = options == null ? PipelineDefinitionOptions.v1Defaults() : options;
    }

    public PipelineDraft(String name, String description, boolean enabled, List<Stage> stages) {
        this(name, description, enabled, stages, PipelineDefinitionOptions.v1Defaults());
    }

    public record Stage(
            String stageKey,
            PipelineStageKind kind,
            int positionIndex,
            int configVersion,
            PipelineStageConfig config,
            String configJson,
            PipelineFailurePolicy failurePolicy,
            PipelineRunIf runIf,
            int timeoutSeconds,
            boolean enabled,
            String parallelGroup,
            List<PipelineDependency> dependsOn,
            PipelineStageOrchestration orchestration)
            implements PipelineStageViewSource {

        public Stage {
            dependsOn = dependsOn == null ? List.of() : List.copyOf(dependsOn);
            orchestration = orchestration == null ? PipelineStageOrchestration.empty() : orchestration;
        }

        public Stage(
                String stageKey,
                PipelineStageKind kind,
                int positionIndex,
                int configVersion,
                PipelineStageConfig config,
                String configJson,
                PipelineFailurePolicy failurePolicy,
                PipelineRunIf runIf,
                int timeoutSeconds,
                boolean enabled,
                String parallelGroup) {
            this(
                    stageKey,
                    kind,
                    positionIndex,
                    configVersion,
                    config,
                    configJson,
                    failurePolicy,
                    runIf,
                    timeoutSeconds,
                    enabled,
                    parallelGroup,
                    List.of(),
                    PipelineStageOrchestration.empty());
        }

        public static Stage from(PipelineStageViewSource stage) {
            return new Stage(
                    stage.stageKey(),
                    stage.kind(),
                    stage.positionIndex(),
                    stage.configVersion(),
                    stage.config(),
                    PipelineJson.writeConfig(stage.config()),
                    stage.failurePolicy(),
                    stage.runIf(),
                    stage.timeoutSeconds(),
                    stage.enabled(),
                    stage.parallelGroup(),
                    stage.dependsOn(),
                    stage.orchestration());
        }
    }
}
