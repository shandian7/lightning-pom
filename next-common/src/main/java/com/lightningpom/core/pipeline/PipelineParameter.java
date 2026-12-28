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
import java.util.Objects;

/** One typed trigger parameter declared by a v2 pipeline definition. */
public record PipelineParameter(
        String name, Type type, boolean required, Object defaultValue, List<String> enumValues, String description) {

    public enum Type {
        STRING,
        NUMBER,
        BOOLEAN,
        JSON,
        SECRET
    }

    /**
     * Wire-compatible constructor accepting the derived secret flag; the type remains authoritative so a
     * payload cannot mark a non-secret parameter as secret.
     */
    public PipelineParameter(
            String name,
            Type type,
            boolean required,
            Object defaultValue,
            List<String> enumValues,
            String description,
            boolean secret) {
        this(name, type, required, defaultValue, enumValues, description);
    }

    public PipelineParameter {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(type, "type");
        enumValues = enumValues == null ? List.of() : List.copyOf(enumValues);
        description = description == null ? "" : description;
    }

    public boolean secret() {
        return type == Type.SECRET;
    }
}
