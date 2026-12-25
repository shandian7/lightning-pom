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
package com.lightningpom.core.pipeline;

import java.util.List;

/** Format and orchestration policy shared by definitions and tenant-local templates. */
public record PipelineDefinitionOptions(
        int formatVersion,
        int maxParallelStages,
        int maxParallelInstances,
        PipelineFailurePolicy defaultFailurePolicy,
        int runTimeoutSeconds,
        List<PipelineParameter> parameters,
        PipelineConcurrency concurrency) {

    public PipelineDefinitionOptions {
        defaultFailurePolicy = defaultFailurePolicy == null
                ? (formatVersion == 2 ? PipelineFailurePolicy.STOP_PIPELINE : PipelineFailurePolicy.STOP)
                : defaultFailurePolicy;
        parameters = parameters == null ? List.of() : List.copyOf(parameters);
        if (concurrency != null) {
            concurrency = concurrency.withStageLimit(maxParallelStages);
        }
    }

    public static PipelineDefinitionOptions v1Defaults() {
        return new PipelineDefinitionOptions(1, 8, 100, PipelineFailurePolicy.STOP, 86400, List.of(), null);
    }

    public static PipelineDefinitionOptions v2Defaults() {
        return new PipelineDefinitionOptions(2, 8, 100, PipelineFailurePolicy.STOP_PIPELINE, 86400, List.of(), null);
    }
}
