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

import java.util.List;
import java.util.Map;

/** Bounded Cartesian fan-out for a v2 stage. */
public record PipelineMatrix(
        Map<String, Object> axes,
        List<Map<String, Object>> include,
        List<Map<String, Object>> exclude,
        int maxInstances,
        FailureMode failureMode,
        Integer quorum,
        Integer maxFailures,
        Collect collect) {

    public enum FailureMode {
        ALL,
        QUORUM,
        ANY
    }

    public enum Collect {
        LIST,
        MAP,
        FIRST
    }

    public PipelineMatrix {
        axes = PipelineValues.immutableMap(axes);
        include = PipelineValues.immutableMaps(include);
        exclude = PipelineValues.immutableMaps(exclude);
        maxInstances = maxInstances <= 0 ? 100 : maxInstances;
        failureMode = failureMode == null ? FailureMode.ALL : failureMode;
        collect = collect == null ? Collect.LIST : collect;
    }
}
