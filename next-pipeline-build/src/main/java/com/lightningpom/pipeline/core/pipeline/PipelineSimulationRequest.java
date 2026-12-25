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

import java.util.Map;

/** Explicit inputs to a side-effect-free graph simulation. */
public record PipelineSimulationRequest(
        Map<String, Object> parameters,
        Map<String, String> statuses,
        Map<String, Map<String, Object>> outputs,
        boolean dryRun) {

    public PipelineSimulationRequest {
        parameters = parameters == null ? Map.of() : Map.copyOf(parameters);
        statuses = statuses == null ? Map.of() : Map.copyOf(statuses);
        outputs = outputs == null ? Map.of() : Map.copyOf(outputs);
    }

    public PipelineSimulationRequest(Map<String, Object> parameters, Map<String, String> statuses) {
        this(parameters, statuses, Map.of(), false);
    }
}
