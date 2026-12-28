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

import java.math.BigDecimal;
import java.util.Map;

/** Scalar coercion, equality, ordering and size helpers shared by the expression operator classes. */
final class PipelineScalarValues {

    private PipelineScalarValues() {}

    static boolean equal(Object left, Object right) {
        if (left == null || right == null) {
            return left == right;
        }
        if (left instanceof Number && right instanceof Number) {
            return number(left) == number(right);
        }
        return left.equals(right);
    }

    static int compare(Object left, Object right) {
        if (left instanceof Number && right instanceof Number) {
            return Double.compare(number(left), number(right));
        }
        if (left instanceof String leftText && right instanceof String rightText) {
            return leftText.compareTo(rightText);
        }
        throw new PipelineConditionInvalidException("values are not comparable");
    }

    static double number(Object value) {
        if (value instanceof Number number) {
            return number.doubleValue();
        }
        if (value instanceof String text) {
            return parseNumber(text);
        }
        throw new PipelineConditionInvalidException("value is not numeric");
    }

    private static double parseNumber(String text) {
        try {
            return new BigDecimal(text).doubleValue();
        } catch (NumberFormatException _) {
            throw new PipelineConditionInvalidException("value is not numeric");
        }
    }

    static int size(Object value) {
        if (value instanceof String text) {
            return text.length();
        }
        if (value instanceof Map<?, ?> map) {
            return map.size();
        }
        if (value instanceof java.util.List<?> list) {
            return list.size();
        }
        throw new PipelineConditionInvalidException("value has no size");
    }

    static Object child(Object value, String key) {
        return value instanceof Map<?, ?> map ? map.get(key) : null;
    }
}
