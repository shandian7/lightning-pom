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

/** Logical, comparison and arithmetic binary operators for {@link PipelineExpressionEvaluator}. */
final class PipelineBinaryOperator {

    private PipelineBinaryOperator() {}

    static Object apply(PipelineCompiledExpression.Binary binary, Map<String, Object> context, long deadline) {
        Object left = PipelineExpressionEvaluator.evaluateNode(binary.left(), context, deadline);
        String operator = binary.operator();
        if (operator.equals("&&") && !(Boolean) left) {
            return false;
        }
        if (operator.equals("||") && (Boolean) left) {
            return true;
        }
        Object right = PipelineExpressionEvaluator.evaluateNode(binary.right(), context, deadline);
        return operation(operator, left, right);
    }

    private static final java.util.Set<String> LOGIC_COMPARE =
            java.util.Set.of("&&", "||", "==", "!=", "<", ">", "<=", ">=");
    private static final java.util.Set<String> ARITHMETIC = java.util.Set.of("+", "-", "*", "/", "%");

    private static Object operation(String operator, Object left, Object right) {
        if (LOGIC_COMPARE.contains(operator)) {
            return logicOrCompare(operator, left, right);
        }
        if (ARITHMETIC.contains(operator)) {
            return arithmetic(operator, left, right);
        }
        throw new PipelineConditionInvalidException("unsupported operator " + operator);
    }

    private static Object logicOrCompare(String operator, Object left, Object right) {
        return switch (operator) {
            case "&&" -> (Boolean) left && (Boolean) right;
            case "||" -> (Boolean) left || (Boolean) right;
            case "==" -> PipelineScalarValues.equal(left, right);
            case "!=" -> !PipelineScalarValues.equal(left, right);
            case "<" -> PipelineScalarValues.compare(left, right) < 0;
            case ">" -> PipelineScalarValues.compare(left, right) > 0;
            case "<=" -> PipelineScalarValues.compare(left, right) <= 0;
            default -> PipelineScalarValues.compare(left, right) >= 0;
        };
    }

    private static Object arithmetic(String operator, Object left, Object right) {
        return switch (operator) {
            case "+" ->
                left instanceof String || right instanceof String
                        ? String.valueOf(left) + String.valueOf(right)
                        : PipelineScalarValues.number(left) + PipelineScalarValues.number(right);
            case "-" -> PipelineScalarValues.number(left) - PipelineScalarValues.number(right);
            case "*" -> PipelineScalarValues.number(left) * PipelineScalarValues.number(right);
            case "/" -> PipelineScalarValues.number(left) / PipelineScalarValues.number(right);
            default -> PipelineScalarValues.number(left) % PipelineScalarValues.number(right);
        };
    }
}
