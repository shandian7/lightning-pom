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

import com.lightningpom.core.pipeline.PipelineParameter;
import java.util.Map;

/** One typed output published by a successful v2 stage. */
public record PipelineOutput(
        String name,
        PipelineParameter.Type type,
        String from,
        String description,
        Map<String, Object> schema,
        PipelineMatrix.Collect collect) {

    /** Wire-compatible constructor accepting the derived secret flag; the type remains authoritative. */
    public PipelineOutput(
            String name,
            PipelineParameter.Type type,
            String from,
            boolean secret,
            String description,
            Map<String, Object> schema,
            PipelineMatrix.Collect collect) {
        this(name, type, from, description, schema, collect);
    }

    public PipelineOutput {
        type = type == null ? PipelineParameter.Type.STRING : type;
        description = description == null ? "" : description;
        schema = PipelineValues.immutableMap(schema);
        collect = collect == null ? PipelineMatrix.Collect.LIST : collect;
    }

    public boolean secret() {
        return type == PipelineParameter.Type.SECRET;
    }

    public PipelineExpressionType expressionType() {
        return switch (type) {
            case STRING -> PipelineExpressionType.STRING;
            case NUMBER -> PipelineExpressionType.NUMBER;
            case BOOLEAN -> PipelineExpressionType.BOOLEAN;
            case JSON -> PipelineExpressionType.JSON;
            case SECRET -> PipelineExpressionType.SECRET;
        };
    }
}
