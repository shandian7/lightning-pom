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

import com.lightningpom.core.pipeline.PipelineConcurrency;
import com.lightningpom.core.pipeline.PipelineDefinitionOptions;
import com.lightningpom.core.pipeline.PipelineDependency;
import com.lightningpom.core.pipeline.PipelineFailurePolicy;
import com.lightningpom.core.pipeline.PipelineParameter;
import java.util.List;

/** Minimal deterministic JSON writer for immutable pipeline snapshots; parsing stays at the adapter boundary. */
public final class PipelineJson {

    private PipelineJson() {}

    public static String writeSnapshot(PipelineDefinitionSnapshot snapshot) {
        return PipelineDefinitionJson.writeSnapshot(snapshot);
    }

    public static String writeStages(List<PipelineStageSnapshot> stages) {
        return PipelineDefinitionJson.writeStages(stages);
    }

    public static String writeConfig(PipelineStageConfig config) {
        return PipelineDefinitionJson.writeConfig(config);
    }

    public static String writeDefinitionOptions(PipelineDefinitionOptions options) {
        return PipelineDefinitionJson.writeDefinitionOptions(options);
    }

    public static String writeParameters(List<PipelineParameter> parameters) {
        return PipelineDefinitionJson.writeParameters(parameters);
    }

    public static String writeConcurrency(PipelineConcurrency concurrency) {
        return PipelineDefinitionJson.writeConcurrency(concurrency);
    }

    public static String writeDependencies(List<PipelineDependency> dependencies) {
        return PipelineDefinitionJson.writeDependencies(dependencies);
    }

    public static String writeStageOrchestration(PipelineStageOrchestration orchestration) {
        return PipelineOrchestrationJson.write(orchestration);
    }

    public static String writeStageOrchestration(
            PipelineStageOrchestration orchestration, PipelineFailurePolicy failurePolicy) {
        return PipelineOrchestrationJson.write(orchestration, failurePolicy);
    }

    public static String writeValue(Object value) {
        return PipelineDefinitionJson.writeValue(value);
    }
}
