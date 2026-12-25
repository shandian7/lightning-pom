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
package com.lightningpom.pipeline.controlplane.pipeline;

import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import java.time.Instant;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.Map;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/** Reads the frozen run facts used by chain conditions and parameter mappings. */
final class PipelineChainPayloads {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private PipelineChainPayloads() {}

    static PipelineDefinitionSnapshot snapshot(PipelineRun run) {
        try {
            return MAPPER.readValue(run.definitionSnapshotJson(), PipelineDefinitionSnapshot.class);
        } catch (JacksonException | IllegalArgumentException _) {
            return null;
        }
    }

    static Map<String, Object> context(PipelineRun run, Instant now) {
        try {
            Map<String, Object> context = new LinkedHashMap<>();
            context.put("params", MAPPER.readValue(run.execution().parametersJson(), Map.class));
            context.put("outputs", MAPPER.readValue(run.execution().outputsJson(), Map.class));
            context.put(
                    "run",
                    Map.of(
                            "id", run.id().toString(),
                            "trigger", run.triggerSource().name(),
                            "chainDepth", run.execution().chainDepth()));
            context.put(
                    "system",
                    Map.of(
                            "now",
                            now.toEpochMilli(),
                            "timezone",
                            ZoneId.systemDefault().getId()));
            return context;
        } catch (JacksonException | IllegalArgumentException _) {
            return null;
        }
    }
}
