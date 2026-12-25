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

/** Read-only names visible while compiling one condition. */
public record PipelineExpressionScope(
        Map<String, PipelineExpressionType> parameters,
        Map<String, Stage> stages,
        boolean matrixContext,
        boolean repeatContext) {

    public PipelineExpressionScope {
        parameters = parameters == null ? Map.of() : Map.copyOf(parameters);
        stages = stages == null ? Map.of() : Map.copyOf(stages);
    }

    public record Stage(
            PipelineExpressionType status,
            PipelineExpressionType attempt,
            Map<String, PipelineExpressionType> outputs) {

        public Stage {
            status = status == null ? PipelineExpressionType.STRING : status;
            attempt = attempt == null ? PipelineExpressionType.NUMBER : attempt;
            outputs = outputs == null ? Map.of() : Map.copyOf(outputs);
        }

        public static Stage of(Map<String, PipelineExpressionType> outputs) {
            return new Stage(PipelineExpressionType.STRING, PipelineExpressionType.NUMBER, outputs);
        }
    }
}
