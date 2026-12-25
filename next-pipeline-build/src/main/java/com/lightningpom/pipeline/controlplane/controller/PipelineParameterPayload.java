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
package com.lightningpom.pipeline.controlplane.controller;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.lightningpom.core.pipeline.PipelineParameter;
import java.util.List;

/** HTTP shape for a pipeline parameter; the public JSON field is named {@code enum}. */
public record PipelineParameterPayload(
        String name,
        PipelineParameter.Type type,
        boolean required,
        Object defaultValue,
        @JsonProperty("enum") List<String> enumValues,
        String description,
        boolean secret) {

    public PipelineParameterPayload {
        enumValues = enumValues == null ? List.of() : List.copyOf(enumValues);
        description = description == null ? "" : description;
    }

    public static PipelineParameterPayload of(PipelineParameter parameter) {
        return new PipelineParameterPayload(
                parameter.name(),
                parameter.type(),
                parameter.required(),
                parameter.defaultValue(),
                parameter.enumValues(),
                parameter.description(),
                parameter.secret());
    }

    public PipelineParameter toCore() {
        return new PipelineParameter(name, type, required, defaultValue, enumValues, description, secret);
    }
}
