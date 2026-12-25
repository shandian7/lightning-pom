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
package com.lightningpom.pipeline.infra.jdbc.pipeline;

import com.lightningpom.core.pipeline.PipelineConcurrency;
import com.lightningpom.core.pipeline.PipelineParameter;
import java.util.ArrayList;
import java.util.List;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Boundary mapping for JSON field names that are not legal Java identifiers. */
final class JdbcPipelineJson {

    private JdbcPipelineJson() {}

    static List<PipelineParameter> parameters(ObjectMapper mapper, String json) {
        try {
            JsonNode array = mapper.readTree(json);
            List<PipelineParameter> parameters = new ArrayList<>();
            for (JsonNode node : array) {
                JsonNode values = node.path("enum");
                List<String> enumValues = new ArrayList<>();
                values.forEach(value -> enumValues.add(value.asString()));
                parameters.add(new PipelineParameter(
                        node.path("name").asString(),
                        PipelineParameter.Type.valueOf(node.path("type").asString()),
                        node.path("required").asBoolean(),
                        node.has("default") ? mapper.convertValue(node.get("default"), Object.class) : null,
                        enumValues,
                        node.path("description").asString(""),
                        node.path("secret").asBoolean()));
            }
            return List.copyOf(parameters);
        } catch (JacksonException | IllegalArgumentException invalid) {
            throw new IllegalStateException("stored pipeline parameters are invalid", invalid);
        }
    }

    static PipelineConcurrency concurrency(ObjectMapper mapper, String json) {
        if (json == null || json.isBlank() || json.equals("{}")) {
            return null;
        }
        try {
            return mapper.readValue(json, PipelineConcurrency.class);
        } catch (JacksonException | IllegalArgumentException invalid) {
            throw new IllegalStateException("stored pipeline concurrency policy is invalid", invalid);
        }
    }
}
