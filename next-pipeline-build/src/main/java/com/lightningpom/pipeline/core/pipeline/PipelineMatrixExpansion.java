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

import com.lightningpom.core.pipeline.PipelineLimitExceededException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Cartesian product and include/exclude filtering for a stage matrix. */
final class PipelineMatrixExpansion {

    private PipelineMatrixExpansion() {}

    static List<Map<String, Object>> expand(PipelineStageSnapshot stage, PipelineInstancePlanner.Environment env) {
        PipelineMatrix matrix = stage.orchestration().matrix();
        if (matrix == null) {
            return List.of(Map.of());
        }
        List<Map<String, Object>> values = new ArrayList<>(List.of(Map.of()));
        for (Map.Entry<String, Object> axis : matrix.axes().entrySet()) {
            values = expandAxis(stage, env, values, axis.getKey(), axis.getValue(), matrix.maxInstances());
        }
        return finish(values, matrix);
    }

    private static List<Map<String, Object>> expandAxis(
            PipelineStageSnapshot stage,
            PipelineInstancePlanner.Environment env,
            List<Map<String, Object>> values,
            String key,
            Object axisValue,
            int maxInstances) {
        List<?> list = axisValues(stage, env, axisValue);
        List<Map<String, Object>> expanded = new ArrayList<>();
        for (Map<String, Object> current : values) {
            for (Object item : list) {
                Map<String, Object> next = new LinkedHashMap<>(current);
                next.put(key, item);
                expanded.add(Map.copyOf(next));
                if (expanded.size() > maxInstances) {
                    throw new PipelineLimitExceededException("matrix expansion exceeds maxInstances");
                }
            }
        }
        return expanded;
    }

    private static List<?> axisValues(
            PipelineStageSnapshot stage, PipelineInstancePlanner.Environment env, Object raw) {
        Object value = raw instanceof String expression
                ? PipelineInstancePlanner.evaluate(expression, stage, env, Map.of(), Map.of())
                : raw;
        if (!(value instanceof List<?> list)) {
            throw new PipelineConditionInvalidException("matrix axis must evaluate to a list");
        }
        if (list.isEmpty() || list.size() > 100) {
            throw new PipelineLimitExceededException("matrix axis must contain 1 to 100 values");
        }
        return list;
    }

    private static List<Map<String, Object>> finish(List<Map<String, Object>> values, PipelineMatrix matrix) {
        for (Map<String, Object> include : matrix.include()) {
            if (!values.contains(include)) {
                values.add(PipelineValues.immutableMap(include));
            }
        }
        values.removeIf(matrix.exclude()::contains);
        if (values.isEmpty()) {
            throw new PipelineLimitExceededException("matrix expansion produced no instances");
        }
        if (values.size() > matrix.maxInstances()) {
            throw new PipelineLimitExceededException("matrix expansion exceeds maxInstances");
        }
        return List.copyOf(values);
    }
}
