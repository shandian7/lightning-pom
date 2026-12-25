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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;

class PipelineExpressionEvaluatorTest {

    @Test
    void evaluatesFunctionsListsArithmeticAndJsonPath() {
        PipelineCompiledExpression expression = PipelineExpressionCompiler.compile(
                "contains('abc', 'b') && startsWith('abc', 'a') && endsWith('abc', 'c')"
                        + " && matches('abc', '^a') && size([1, 2]) == 2 && !isEmpty('x')"
                        + " && coalesce(null, 3) == 3 && toNumber('4') + 2 * 3 == 10"
                        + " && toString(4) == '4' && jsonPath(params.payload, '$.ready') == true"
                        + " && 'beta' > 'alpha'",
                new PipelineExpressionScope(Map.of("payload", PipelineExpressionType.JSON), null, false, false));

        assertEquals(true, evaluate(expression, Map.of("params", Map.of("payload", Map.of("ready", true)))));
    }

    @Test
    void shortCircuitsBooleanOperatorsAndHashesStrings() {
        PipelineExpressionScope scope =
                new PipelineExpressionScope(Map.of("missing", PipelineExpressionType.NUMBER), null, false, false);
        assertEquals(false, evaluate(compile("false && params.missing == 1", scope), Map.of()));
        assertEquals(true, evaluate(compile("true || params.missing == 1", scope), Map.of()));
        assertEquals(64, ((String) evaluate(compile("sha256('abc')"), Map.of())).length());
    }

    @Test
    void secretReferencesCanOnlyBeNullChecked() {
        PipelineExpressionScope scope =
                new PipelineExpressionScope(Map.of("token", PipelineExpressionType.SECRET), null, false, false);

        assertEquals(true, evaluate(compile("params.token == null", scope), Map.of("params", Map.of())));
        assertEquals(
                false,
                evaluate(
                        compile("params.token == null", scope),
                        Map.of("params", Map.of("token", "00000000-0000-0000-0000-000000000001"))));
        assertThrows(PipelineConditionInvalidException.class, () -> compile("toString(params.token)", scope));

        assertEquals(false, evaluate(compile("isAvailable(params.token)", scope), Map.of("params", Map.of())));
        assertEquals(
                true,
                evaluate(
                        compile("isAvailable(params.token)", scope),
                        Map.of("params", Map.of("token", "00000000-0000-0000-0000-000000000001"))));
        assertEquals(true, evaluate(compile("!isSet(params.token)", scope), Map.of("params", Map.of())));
    }

    @Test
    void rejectsUnsafeRegexAndMalformedJsonPath() {
        assertThrows(PipelineConditionInvalidException.class, () -> compile("matches('aaaa', '(a+)+')"));
        assertThrows(PipelineConditionInvalidException.class, () -> compile("matches('aaaa', '(a|aa)+')"));
        assertThrows(PipelineConditionInvalidException.class, () -> compile("matches('aaaa', 'a.*b.*c')"));
        assertThrows(PipelineConditionInvalidException.class, () -> compile("matches('aaaa', '(a?){1000}')"));
        assertThrows(
                PipelineConditionInvalidException.class,
                () -> evaluate(compile("jsonPath('{}', '$.items[')"), Map.of()));
    }

    private static PipelineCompiledExpression compile(String source) {
        return PipelineExpressionCompiler.compile(source, new PipelineExpressionScope(null, null, false, false));
    }

    private static PipelineCompiledExpression compile(String source, PipelineExpressionScope scope) {
        return PipelineExpressionCompiler.compile(source, scope);
    }

    private static Object evaluate(PipelineCompiledExpression expression, Map<String, Object> context) {
        return PipelineExpressionEvaluator.evaluate(expression, context, Duration.ofMillis(100));
    }
}
