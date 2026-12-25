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
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class PipelineExpressionCompilerTest {

    @Test
    void compilesTypedParametersUpstreamOutputsAndWhitelistedFunctions() {
        PipelineExpressionScope scope = new PipelineExpressionScope(
                Map.of(
                        "env", PipelineExpressionType.STRING,
                        "token", PipelineExpressionType.SECRET),
                Map.of(
                        "build",
                        PipelineExpressionScope.Stage.of(Map.of(
                                "digest", PipelineExpressionType.STRING,
                                "retryable", PipelineExpressionType.BOOLEAN))),
                false,
                false);

        PipelineCompiledExpression expression = PipelineExpressionCompiler.compile(
                "params.env == 'prod' && startsWith(stages.build.outputs.digest, 'sha')"
                        + " && size(stages.build.outputs.digest) > 8 && params.token == null",
                scope);

        assertEquals(PipelineExpressionType.BOOLEAN, expression.type());
        assertEquals(Set.of("params.env", "params.token", "stages.build.outputs.digest"), expression.references());
    }

    @Test
    void rejectsUnknownReferencesTypeErrorsAndSecretDisclosure() {
        PipelineExpressionScope scope = new PipelineExpressionScope(
                Map.of("token", PipelineExpressionType.SECRET),
                Map.of("build", PipelineExpressionScope.Stage.of(Map.of())),
                false,
                false);

        assertThrows(
                PipelineConditionInvalidException.class,
                () -> PipelineExpressionCompiler.compile("params.missing == 'x'", scope));
        assertThrows(
                PipelineConditionInvalidException.class,
                () -> PipelineExpressionCompiler.compile("stages.other.status == 'SUCCEEDED'", scope));
        assertThrows(
                PipelineConditionInvalidException.class,
                () -> PipelineExpressionCompiler.compile("params.token == 'plain'", scope));
        assertThrows(
                PipelineConditionInvalidException.class,
                () -> PipelineExpressionCompiler.compile("toString(params.token) == 'plain'", scope));
        assertThrows(
                PipelineConditionInvalidException.class,
                () -> PipelineExpressionCompiler.compile("params.token + 1 > 2", scope));
    }

    @Test
    void rejectsCodeExecutionUnknownFunctionsAndMalformedRegex() {
        PipelineExpressionScope scope = new PipelineExpressionScope(null, null, false, false);

        for (String source : List.of(
                "java.lang.Runtime.getRuntime()",
                "eval('1')",
                "matches('abc', '[')",
                "true = false",
                "contains('abc')")) {
            assertThrows(
                    PipelineConditionInvalidException.class, () -> PipelineExpressionCompiler.compile(source, scope));
        }
    }

    @Test
    void enforcesExpressionSizeAndNestingLimits() {
        PipelineExpressionScope scope = new PipelineExpressionScope(null, null, false, false);

        assertThrows(
                PipelineConditionInvalidException.class,
                () -> PipelineExpressionCompiler.compile(
                        "'" + "x".repeat(PipelineExpressionCompiler.MAX_EXPRESSION_BYTES) + "'", scope));
        assertThrows(
                PipelineConditionInvalidException.class,
                () -> PipelineExpressionCompiler.compile("(".repeat(80) + "true" + ")".repeat(80), scope));
    }

    @Test
    void compilesEveryWhitelistedFunctionListAndUnaryOperator() {
        PipelineExpressionScope scope = new PipelineExpressionScope(
                Map.of("payload", PipelineExpressionType.JSON, "number", PipelineExpressionType.NUMBER),
                null,
                true,
                true);
        PipelineCompiledExpression expression = PipelineExpressionCompiler.compile(
                "!isEmpty([1, 2]) && -params.number + 2 * 3 == 5"
                        + " && contains('abc', 'b') && startsWith('abc', 'a') && endsWith('abc', 'c')"
                        + " && matches('abc', '^a') && size([1, 2]) == 2"
                        + " && coalesce(null, false) == false && toNumber('2') == 2"
                        + " && toString(params.number) == '2' && sha256('abc') != ''"
                        + " && jsonPath(params.payload, '$.ready') == true"
                        + " && matrix.os == 'linux' && repeat.index == 0"
                        + " && run.id != '' && run.trigger == 'MANUAL' && run.chainDepth == 0"
                        + " && system.now > 0 && system.timezone == 'UTC'",
                scope);

        assertEquals(PipelineExpressionType.BOOLEAN, expression.type());
        assertEquals(
                PipelineExpressionType.LIST,
                PipelineExpressionCompiler.compile("[1, 'a', true]", scope).type());
    }

    @Test
    void rejectsFunctionArityTypesAndUnknownSystemReferences() {
        PipelineExpressionScope scope = new PipelineExpressionScope(
                Map.of("text", PipelineExpressionType.STRING, "flag", PipelineExpressionType.BOOLEAN),
                null,
                false,
                false);

        for (String source : List.of(
                "size(1)",
                "contains('a', 1)",
                "toNumber(null)",
                "sha256(1)",
                "jsonPath('{}', 1)",
                "coalesce('a', 1)",
                "run.unknown == 1",
                "system.unknown == 1",
                "matrix.os == 'linux'",
                "repeat.index == 1",
                "!params.text",
                "-params.text > 1",
                "params.text < 1",
                "params.text == 1")) {
            assertThrows(
                    PipelineConditionInvalidException.class, () -> PipelineExpressionCompiler.compile(source, scope));
        }
    }

    @Test
    void secretAvailabilityIsBooleanWithoutReadingTheValue() {
        PipelineExpressionScope scope = new PipelineExpressionScope(
                Map.of("token", PipelineExpressionType.SECRET, "env", PipelineExpressionType.STRING),
                null,
                false,
                false);

        PipelineCompiledExpression expression =
                PipelineExpressionCompiler.compile("isAvailable(params.token) && params.env == 'prod'", scope);
        assertEquals(PipelineExpressionType.BOOLEAN, expression.type());
        assertEquals(Set.of("params.token", "params.env"), expression.references());

        PipelineCompiledExpression negated =
                PipelineExpressionCompiler.compile("!isSet(params.token) || isAvailable(params.token)", scope);
        assertEquals(PipelineExpressionType.BOOLEAN, negated.type());

        assertThrows(
                PipelineConditionInvalidException.class,
                () -> PipelineExpressionCompiler.compile("isAvailable('literal')", scope));
        assertThrows(
                PipelineConditionInvalidException.class,
                () -> PipelineExpressionCompiler.compile("isAvailable()", scope));
        assertThrows(
                PipelineConditionInvalidException.class,
                () -> PipelineExpressionCompiler.compile("params.token", scope));
    }

    @Test
    void coalesceAndJsonPathKeepReadOnlyTypes() {
        PipelineExpressionScope scope =
                new PipelineExpressionScope(Map.of("payload", PipelineExpressionType.JSON), null, false, false);

        PipelineCompiledExpression expression = PipelineExpressionCompiler.compile(
                "coalesce(jsonPath(params.payload, '$.ready'), false) == true", scope);

        assertEquals(PipelineExpressionType.BOOLEAN, expression.type());
        assertTrue(expression.references().contains("params.payload"));
    }
}
