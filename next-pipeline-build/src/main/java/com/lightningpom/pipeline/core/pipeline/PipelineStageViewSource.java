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

public interface PipelineStageViewSource {
    String stageKey();

    PipelineStageKind kind();

    int positionIndex();

    int configVersion();

    PipelineStageConfig config();

    default String configJson() {
        return PipelineJson.writeConfig(config());
    }

    PipelineFailurePolicy failurePolicy();

    PipelineRunIf runIf();

    int timeoutSeconds();

    boolean enabled();

    String parallelGroup();

    List<PipelineDependency> dependsOn();

    PipelineStageOrchestration orchestration();
}
