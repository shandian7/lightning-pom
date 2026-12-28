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

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Bounded evaluator for the compiled declarative expression subset. Binary operators, function
 * calls and JSONPath walking live in {@link PipelineBinaryOperator}, {@link PipelineFunctionCalls}
 * and {@link PipelineJsonPath}; scalar coercion lives in {@link PipelineScalarValues}.
 */
public final class PipelineExpressionEvaluator {

    private PipelineExpressionEvaluator() {}

    public static Object evaluate(
            PipelineCompiledExpression expression, Map<String, Object> context, Duration timeout) {
        if (expression == null || context == null) {
            throw new PipelineConditionInvalidException("expression and context are required");
        }
        long deadline = System.nanoTime() + timeout.toNanos();
        return evaluateNode(expression.root(), context, deadline);
    }

    static Object evaluateNode(PipelineCompiledExpression.Node node, Map<String, Object> context, long deadline) {
        checkDeadline(deadline);
        if (node instanceof PipelineCompiledExpression.Literal literal) {
            return literal.value();
        }
        if (node instanceof PipelineCompiledExpression.Variable variable) {
            return variable(variable.path(), context);
        }
        if (node instanceof PipelineCompiledExpression.ListValue list) {
            return listValue(list, context, deadline);
        }
        if (node instanceof PipelineCompiledExpression.Unary unary) {
            return unary(unary, context, deadline);
        }
        if (node instanceof PipelineCompiledExpression.Binary binary) {
            return PipelineBinaryOperator.apply(binary, context, deadline);
        }
        if (node instanceof PipelineCompiledExpression.Function function) {
            return PipelineFunctionCalls.apply(function, context, deadline);
        }
        throw new PipelineConditionInvalidException("unsupported expression node");
    }

    private static Object listValue(
            PipelineCompiledExpression.ListValue list, Map<String, Object> context, long deadline) {
        List<Object> values = new ArrayList<>();
        for (PipelineCompiledExpression.Node item : list.items()) {
            values.add(evaluateNode(item, context, deadline));
        }
        return List.copyOf(values);
    }

    private static Object unary(PipelineCompiledExpression.Unary unary, Map<String, Object> context, long deadline) {
        Object value = evaluateNode(unary.argument(), context, deadline);
        if (unary.operator().equals("!")) {
            return !(Boolean) value;
        }
        return -PipelineScalarValues.number(value);
    }

    private static Object variable(List<String> path, Map<String, Object> context) {
        Object value = context;
        for (String part : path) {
            value = value instanceof Map<?, ?> map ? map.get(part) : null;
            if (value == null) {
                return null;
            }
        }
        return value;
    }

    static void checkDeadline(long deadline) {
        if (System.nanoTime() > deadline) {
            throw new PipelineConditionInvalidException("condition evaluation timed out");
        }
    }
}
