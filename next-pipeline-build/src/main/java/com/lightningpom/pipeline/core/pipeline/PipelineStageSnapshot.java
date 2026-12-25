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

import com.lightningpom.core.pipeline.PipelineDependency;
import com.lightningpom.core.pipeline.PipelineFailurePolicy;
import com.lightningpom.core.pipeline.PipelineStageKind;
import java.util.List;
import java.util.Objects;

/** Immutable stage configuration captured when a run is created. */
public record PipelineStageSnapshot(
        String stageKey,
        PipelineStageKind kind,
        int positionIndex,
        int configVersion,
        PipelineStageConfig config,
        PipelineFailurePolicy failurePolicy,
        PipelineRunIf runIf,
        int timeoutSeconds,
        boolean enabled,
        String parallelGroup,
        List<PipelineDependency> dependsOn,
        PipelineStageOrchestration orchestration)
        implements PipelineStageViewSource {

    public PipelineStageSnapshot {
        Objects.requireNonNull(stageKey, "stageKey");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(config, "config");
        Objects.requireNonNull(failurePolicy, "failurePolicy");
        Objects.requireNonNull(runIf, "runIf");
        dependsOn = dependsOn == null ? List.of() : List.copyOf(dependsOn);
        orchestration = orchestration == null ? PipelineStageOrchestration.empty() : orchestration;
    }

    public PipelineStageSnapshot(
            String stageKey,
            PipelineStageKind kind,
            int positionIndex,
            int configVersion,
            PipelineStageConfig config,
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
                failurePolicy,
                runIf,
                timeoutSeconds,
                enabled,
                parallelGroup,
                List.of(),
                PipelineStageOrchestration.empty());
    }
}
