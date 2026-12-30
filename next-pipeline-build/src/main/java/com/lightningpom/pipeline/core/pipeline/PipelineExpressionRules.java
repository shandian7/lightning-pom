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

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.Function;

/**
 * The per-function, per-operator and per-member rule tables behind {@link PipelineExpressionTypeChecker}.
 * Each entry keeps its own arity, argument-type and error message so the checker stays a traversal plus a
 * dispatch rather than a second copy of the semantics.
 */
final class PipelineExpressionRules {

    static final Set<PipelineExpressionType> SIZEABLE_TYPES = Set.of(
            PipelineExpressionType.STRING,
            PipelineExpressionType.LIST,
            PipelineExpressionType.JSON,
            PipelineExpressionType.ANY);

    static final Set<PipelineExpressionType> NUMERIC_SOURCE_TYPES = Set.of(
            PipelineExpressionType.STRING,
            PipelineExpressionType.NUMBER,
            PipelineExpressionType.BOOLEAN,
            PipelineExpressionType.ANY);

    static final Set<PipelineExpressionType> AVAILABILITY_TYPES =
            Set.of(PipelineExpressionType.SECRET, PipelineExpressionType.ANY, PipelineExpressionType.NULL);

    static final Set<PipelineExpressionType> JSON_SOURCE_TYPES =
            Set.of(PipelineExpressionType.JSON, PipelineExpressionType.STRING, PipelineExpressionType.ANY);

    /** One function invocation: the name it was called by, and its argument nodes. */
    record Call(String name, List<PipelineCompiledExpression.Node> arguments) {}

    /** The two operand types a binary operator has to work on. */
    record Types(PipelineExpressionType left, PipelineExpressionType right) {}

    private static final BiFunction<PipelineExpressionTypeChecker, Call, PipelineExpressionType> COALESCE_RULE =
            (checker, call) -> {
                List<PipelineCompiledExpression.Node> args = call.arguments();
                if (args.isEmpty()) {
                    throw new PipelineConditionInvalidException("coalesce needs at least one argument");
                }
                PipelineExpressionType result = PipelineExpressionType.NULL;
                for (PipelineCompiledExpression.Node argument : args) {
                    PipelineExpressionType type = checker.check(argument);
                    if (type != PipelineExpressionType.NULL) {
                        boolean incompatible = result != PipelineExpressionType.NULL
                                && result != type
                                && result != PipelineExpressionType.ANY
                                && type != PipelineExpressionType.ANY;
                        if (incompatible) {
                            throw new PipelineConditionInvalidException("coalesce arguments have incompatible types");
                        }
                        result = result == PipelineExpressionType.ANY ? result : type;
                    }
                }
                return result;
            };

    private static final BiFunction<PipelineExpressionTypeChecker, Call, PipelineExpressionType> STRING_PREDICATE_RULE =
            (checker, call) -> {
                String name = call.name();
                List<PipelineCompiledExpression.Node> args = call.arguments();
                checker.arity(name, args.size(), 2);
                checker.require(checker.check(args.getFirst()), PipelineExpressionType.STRING, name + " needs strings");
                checker.require(checker.check(args.get(1)), PipelineExpressionType.STRING, name + " needs strings");
                if (name.equals("matches")
                        && args.get(1) instanceof PipelineCompiledExpression.Literal literal
                        && literal.value() instanceof String regex) {
                    PipelineRegexValidator.validateRegex(regex);
                }
                return PipelineExpressionType.BOOLEAN;
            };

    private static final BiFunction<PipelineExpressionTypeChecker, Call, PipelineExpressionType>
            SIZE_OR_EMPTINESS_RULE = (checker, call) -> {
                String name = call.name();
                List<PipelineCompiledExpression.Node> args = call.arguments();
                checker.arity(name, args.size(), 1);
                PipelineExpressionType type = checker.check(args.getFirst());
                if (!SIZEABLE_TYPES.contains(type)) {
                    throw new PipelineConditionInvalidException(name + " needs a string, list or JSON value");
                }
                return name.equals("size") ? PipelineExpressionType.NUMBER : PipelineExpressionType.BOOLEAN;
            };

    private static final BiFunction<PipelineExpressionTypeChecker, Call, PipelineExpressionType> TO_NUMBER_RULE =
            (checker, call) -> {
                checker.arity(call.name(), call.arguments().size(), 1);
                PipelineExpressionType type = checker.check(call.arguments().getFirst());
                if (!NUMERIC_SOURCE_TYPES.contains(type)) {
                    throw new PipelineConditionInvalidException("toNumber cannot read this value type");
                }
                return PipelineExpressionType.NUMBER;
            };

    private static final BiFunction<PipelineExpressionTypeChecker, Call, PipelineExpressionType> AVAILABILITY_RULE =
            (checker, call) -> {
                String name = call.name();
                checker.arity(name, call.arguments().size(), 1);
                PipelineExpressionType type = checker.check(call.arguments().getFirst());
                if (!AVAILABILITY_TYPES.contains(type)) {
                    throw new PipelineConditionInvalidException(name + " needs a secret reference");
                }
                return PipelineExpressionType.BOOLEAN;
            };

    private static final BiFunction<PipelineExpressionTypeChecker, Call, PipelineExpressionType> TO_TEXT_RULE =
            (checker, call) -> {
                checker.arity(call.name(), call.arguments().size(), 1);
                PipelineExpressionType type = checker.check(call.arguments().getFirst());
                if (type == PipelineExpressionType.SECRET) {
                    throw new PipelineConditionInvalidException("toString cannot expose a secret");
                }
                return PipelineExpressionType.STRING;
            };

    private static final BiFunction<PipelineExpressionTypeChecker, Call, PipelineExpressionType> JSON_PATH_RULE =
            (checker, call) -> {
                checker.arity(call.name(), call.arguments().size(), 2);
                PipelineExpressionType source = checker.check(call.arguments().getFirst());
                if (!JSON_SOURCE_TYPES.contains(source)) {
                    throw new PipelineConditionInvalidException("jsonPath needs JSON or text");
                }
                checker.require(
                        checker.check(call.arguments().get(1)),
                        PipelineExpressionType.STRING,
                        "jsonPath needs a string path");
                return PipelineExpressionType.ANY;
            };

    private static final BiFunction<PipelineExpressionTypeChecker, Call, PipelineExpressionType> SHA256_RULE =
            (checker, call) -> {
                checker.arity(call.name(), call.arguments().size(), 1);
                checker.require(
                        checker.check(call.arguments().getFirst()),
                        PipelineExpressionType.STRING,
                        "sha256 needs a string");
                return PipelineExpressionType.STRING;
            };

    private static final BiFunction<PipelineExpressionTypeChecker, Types, PipelineExpressionType> LOGICAL_RULE =
            (checker, types) -> {
                checker.require(types.left(), PipelineExpressionType.BOOLEAN, "logical operators need booleans");
                checker.require(types.right(), PipelineExpressionType.BOOLEAN, "logical operators need booleans");
                return PipelineExpressionType.BOOLEAN;
            };

    private static final BiFunction<PipelineExpressionTypeChecker, Types, PipelineExpressionType> EQUALITY_RULE =
            (checker, types) -> {
                PipelineExpressionType left = types.left();
                PipelineExpressionType right = types.right();
                if (left == PipelineExpressionType.SECRET || right == PipelineExpressionType.SECRET) {
                    boolean nullCheck = left == PipelineExpressionType.NULL || right == PipelineExpressionType.NULL;
                    if (!nullCheck) {
                        throw new PipelineConditionInvalidException(
                                "secret values may only be checked for null or with isAvailable(...)");
                    }
                } else if (!compatible(left, right) && !compatible(right, left)) {
                    throw new PipelineConditionInvalidException("cannot compare " + left + " with " + right);
                }
                return PipelineExpressionType.BOOLEAN;
            };

    private static final BiFunction<PipelineExpressionTypeChecker, Types, PipelineExpressionType> COMPARISON_RULE =
            (checker, types) -> {
                boolean numeric =
                        types.left() == PipelineExpressionType.NUMBER && types.right() == PipelineExpressionType.NUMBER;
                boolean textual =
                        types.left() == PipelineExpressionType.STRING && types.right() == PipelineExpressionType.STRING;
                if (!numeric && !textual) {
                    throw new PipelineConditionInvalidException("comparison needs two numbers or two strings");
                }
                return PipelineExpressionType.BOOLEAN;
            };

    private static final BiFunction<PipelineExpressionTypeChecker, Types, PipelineExpressionType> ARITHMETIC_RULE =
            (checker, types) -> {
                PipelineExpressionType left = types.left();
                PipelineExpressionType right = types.right();
                boolean concatenation =
                        (left == PipelineExpressionType.STRING && right == PipelineExpressionType.STRING)
                                || (left == PipelineExpressionType.ANY && right == PipelineExpressionType.ANY);
                if (concatenation) {
                    return PipelineExpressionType.STRING;
                }
                checker.require(left, PipelineExpressionType.NUMBER, "arithmetic needs numbers");
                checker.require(right, PipelineExpressionType.NUMBER, "arithmetic needs numbers");
                return PipelineExpressionType.NUMBER;
            };

    static final Map<String, BiFunction<PipelineExpressionTypeChecker, Call, PipelineExpressionType>> FUNCTIONS =
            Map.ofEntries(
                    Map.entry("coalesce", COALESCE_RULE),
                    Map.entry("contains", STRING_PREDICATE_RULE),
                    Map.entry("startsWith", STRING_PREDICATE_RULE),
                    Map.entry("endsWith", STRING_PREDICATE_RULE),
                    Map.entry("matches", STRING_PREDICATE_RULE),
                    Map.entry("size", SIZE_OR_EMPTINESS_RULE),
                    Map.entry("isEmpty", SIZE_OR_EMPTINESS_RULE),
                    Map.entry("toNumber", TO_NUMBER_RULE),
                    Map.entry("isAvailable", AVAILABILITY_RULE),
                    Map.entry("isSet", AVAILABILITY_RULE),
                    Map.entry("toString", TO_TEXT_RULE),
                    Map.entry("jsonPath", JSON_PATH_RULE),
                    Map.entry("sha256", SHA256_RULE));

    static final Map<String, BiFunction<PipelineExpressionTypeChecker, Types, PipelineExpressionType>> OPERATORS =
            Map.ofEntries(
                    Map.entry("&&", LOGICAL_RULE),
                    Map.entry("||", LOGICAL_RULE),
                    Map.entry("==", EQUALITY_RULE),
                    Map.entry("!=", EQUALITY_RULE),
                    Map.entry("<", COMPARISON_RULE),
                    Map.entry(">", COMPARISON_RULE),
                    Map.entry("<=", COMPARISON_RULE),
                    Map.entry(">=", COMPARISON_RULE),
                    Map.entry("+", ARITHMETIC_RULE));

    static final Map<String, PipelineExpressionType> RUN_MEMBERS = Map.of(
            "id", PipelineExpressionType.STRING,
            "trigger", PipelineExpressionType.STRING,
            "chainDepth", PipelineExpressionType.NUMBER);

    static final Map<String, PipelineExpressionType> SYSTEM_MEMBERS = Map.of(
            "now", PipelineExpressionType.NUMBER,
            "timezone", PipelineExpressionType.STRING);

    static final Map<String, PipelineExpressionType> REPEAT_MEMBERS = Map.of(
            "index", PipelineExpressionType.NUMBER,
            "outputs", PipelineExpressionType.LIST,
            "item", PipelineExpressionType.ANY);

    static final Map<String, Function<PipelineExpressionScope.Stage, PipelineExpressionType>> STAGE_MEMBERS = Map.of(
            "status", PipelineExpressionScope.Stage::status,
            "attempt", PipelineExpressionScope.Stage::attempt);

    private PipelineExpressionRules() {}

    private static boolean compatible(PipelineExpressionType left, PipelineExpressionType right) {
        return left == right
                || left == PipelineExpressionType.ANY
                || right == PipelineExpressionType.ANY
                || left == PipelineExpressionType.NULL
                || right == PipelineExpressionType.NULL;
    }
}
