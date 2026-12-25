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
import java.util.Objects;

/** One frozen matrix/repeat/target instance of a v2 stage. */
public record PipelineInstanceSpec(
        String instanceKey,
        String baseKey,
        String stageKey,
        int instanceIndex,
        Map<String, Object> matrixValues,
        int repeatIndex,
        Object repeatItem,
        String targetKey) {
    public PipelineInstanceSpec {
        Objects.requireNonNull(instanceKey, "instanceKey");
        Objects.requireNonNull(baseKey, "baseKey");
        matrixValues = PipelineValues.immutableMap(matrixValues);
        targetKey = targetKey == null ? "" : targetKey;
    }
}
