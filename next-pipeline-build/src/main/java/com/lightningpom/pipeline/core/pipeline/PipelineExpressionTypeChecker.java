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

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Type-checks a parsed pipeline expression and collects the references it reads. */
final class PipelineExpressionTypeChecker {

    private static final Set<String> COMPARISON_OPERATORS = Set.of("<", ">", "<=", ">=");

    private final PipelineExpressionScope scope;
    private final Set<String> references = new LinkedHashSet<>();

    PipelineExpressionTypeChecker(PipelineExpressionScope scope) {
        this.scope = scope;
    }

    PipelineExpressionType check(PipelineCompiledExpression.Node node) {
        if (node instanceof PipelineCompiledExpression.Literal literal) {
            return literal.type();
        }
        if (node instanceof PipelineCompiledExpression.Variable variable) {
            return variable(variable.path());
        }
        if (node instanceof PipelineCompiledExpression.ListValue list) {
            list.items().forEach(this::check);
            return PipelineExpressionType.LIST;
        }
        if (node instanceof PipelineCompiledExpression.Unary unary) {
            return unary(unary);
        }
        if (node instanceof PipelineCompiledExpression.Binary binary) {
            return binary(binary);
        }
        if (node instanceof PipelineCompiledExpression.Function function) {
            return function(function);
        }
        throw new PipelineConditionInvalidException("unsupported expression node");
    }

    Set<String> references() {
        return references;
    }

    private PipelineExpressionType unary(PipelineCompiledExpression.Unary unary) {
        PipelineExpressionType argument = check(unary.argument());
        if (unary.operator().equals("!")) {
            require(unary.argument(), argument, PipelineExpressionType.BOOLEAN, "logical negation needs a boolean");
            return PipelineExpressionType.BOOLEAN;
        }
        require(unary.argument(), argument, PipelineExpressionType.NUMBER, "numeric negation needs a number");
        return PipelineExpressionType.NUMBER;
    }

    private PipelineExpressionType binary(PipelineCompiledExpression.Binary binary) {
        PipelineExpressionType left = check(binary.left());
        PipelineExpressionType right = check(binary.right());
        String operator = binary.operator();
        if (operator.equals("&&") || operator.equals("||")) {
            return logical(binary, left, right);
        }
        if (operator.equals("==") || operator.equals("!=")) {
            return equality(left, right);
        }
        if (COMPARISON_OPERATORS.contains(operator)) {
            return comparison(left, right);
        }
        if (operator.equals("+") && isStringConcatenation(left, right)) {
            return PipelineExpressionType.STRING;
        }
        require(binary.left(), left, PipelineExpressionType.NUMBER, "arithmetic needs numbers");
        require(binary.right(), right, PipelineExpressionType.NUMBER, "arithmetic needs numbers");
        return PipelineExpressionType.NUMBER;
    }

    private PipelineExpressionType logical(
            PipelineCompiledExpression.Binary binary, PipelineExpressionType left, PipelineExpressionType right) {
        require(binary.left(), left, PipelineExpressionType.BOOLEAN, "logical operators need booleans");
        require(binary.right(), right, PipelineExpressionType.BOOLEAN, "logical operators need booleans");
        return PipelineExpressionType.BOOLEAN;
    }

    private PipelineExpressionType equality(PipelineExpressionType left, PipelineExpressionType right) {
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
    }

    private PipelineExpressionType comparison(PipelineExpressionType left, PipelineExpressionType right) {
        boolean numeric = left == PipelineExpressionType.NUMBER && right == PipelineExpressionType.NUMBER;
        boolean textual = left == PipelineExpressionType.STRING && right == PipelineExpressionType.STRING;
        if (!numeric && !textual) {
            throw new PipelineConditionInvalidException("comparison needs two numbers or two strings");
        }
        return PipelineExpressionType.BOOLEAN;
    }

    private static boolean isStringConcatenation(PipelineExpressionType left, PipelineExpressionType right) {
        return (left == PipelineExpressionType.STRING && right == PipelineExpressionType.STRING)
                || (left == PipelineExpressionType.ANY && right == PipelineExpressionType.ANY);
    }

    private PipelineExpressionType function(PipelineCompiledExpression.Function function) {
        String name = function.name();
        List<PipelineCompiledExpression.Node> args = function.arguments();
        int count = args.size();
        return switch (name) {
            case "coalesce" -> coalesceType(args);
            case "contains", "startsWith", "endsWith", "matches" -> stringPredicateType(name, args, count);
            case "size", "isEmpty" -> sizeOrEmptinessType(name, args, count);
            case "toNumber" -> toNumberType(name, args, count);
            case "isAvailable", "isSet" -> availabilityType(name, args, count);
            case "toString" -> toTextType(name, args, count);
            case "jsonPath" -> jsonPathType(name, args, count);
            case "sha256" -> sha256Type(name, args, count);
            default -> throw new PipelineConditionInvalidException("unknown condition function '" + name + "'");
        };
    }

    private PipelineExpressionType coalesceType(List<PipelineCompiledExpression.Node> args) {
        if (args.isEmpty()) {
            throw new PipelineConditionInvalidException("coalesce needs at least one argument");
        }
        PipelineExpressionType result = PipelineExpressionType.NULL;
        for (PipelineCompiledExpression.Node argument : args) {
            PipelineExpressionType type = check(argument);
            if (type != PipelineExpressionType.NULL) {
                if (incompatibleCoalesce(result, type)) {
                    throw new PipelineConditionInvalidException("coalesce arguments have incompatible types");
                }
                result = result == PipelineExpressionType.ANY ? result : type;
            }
        }
        return result;
    }

    private static boolean incompatibleCoalesce(PipelineExpressionType result, PipelineExpressionType type) {
        return result != PipelineExpressionType.NULL
                && result != type
                && result != PipelineExpressionType.ANY
                && type != PipelineExpressionType.ANY;
    }

    private PipelineExpressionType stringPredicateType(
            String name, List<PipelineCompiledExpression.Node> args, int count) {
        arity(name, count, 2);
        require(args.getFirst(), check(args.getFirst()), PipelineExpressionType.STRING, name + " needs strings");
        require(args.get(1), check(args.get(1)), PipelineExpressionType.STRING, name + " needs strings");
        if (name.equals("matches")
                && args.get(1) instanceof PipelineCompiledExpression.Literal literal
                && literal.value() instanceof String regex) {
            PipelineRegexValidator.validateRegex(regex);
        }
        return PipelineExpressionType.BOOLEAN;
    }

    private PipelineExpressionType sizeOrEmptinessType(
            String name, List<PipelineCompiledExpression.Node> args, int count) {
        arity(name, count, 1);
        PipelineExpressionType type = check(args.getFirst());
        if (!in(
                type,
                PipelineExpressionType.STRING,
                PipelineExpressionType.LIST,
                PipelineExpressionType.JSON,
                PipelineExpressionType.ANY)) {
            throw new PipelineConditionInvalidException(name + " needs a string, list or JSON value");
        }
        return name.equals("size") ? PipelineExpressionType.NUMBER : PipelineExpressionType.BOOLEAN;
    }

    private PipelineExpressionType toNumberType(String name, List<PipelineCompiledExpression.Node> args, int count) {
        arity(name, count, 1);
        PipelineExpressionType type = check(args.getFirst());
        if (!in(
                type,
                PipelineExpressionType.STRING,
                PipelineExpressionType.NUMBER,
                PipelineExpressionType.BOOLEAN,
                PipelineExpressionType.ANY)) {
            throw new PipelineConditionInvalidException("toNumber cannot read this value type");
        }
        return PipelineExpressionType.NUMBER;
    }

    private PipelineExpressionType availabilityType(
            String name, List<PipelineCompiledExpression.Node> args, int count) {
        arity(name, count, 1);
        PipelineExpressionType type = check(args.getFirst());
        if (!in(type, PipelineExpressionType.SECRET, PipelineExpressionType.ANY, PipelineExpressionType.NULL)) {
            throw new PipelineConditionInvalidException(name + " needs a secret reference");
        }
        return PipelineExpressionType.BOOLEAN;
    }

    private PipelineExpressionType toTextType(String name, List<PipelineCompiledExpression.Node> args, int count) {
        arity(name, count, 1);
        PipelineExpressionType type = check(args.getFirst());
        if (type == PipelineExpressionType.SECRET) {
            throw new PipelineConditionInvalidException("toString cannot expose a secret");
        }
        return PipelineExpressionType.STRING;
    }

    private PipelineExpressionType jsonPathType(String name, List<PipelineCompiledExpression.Node> args, int count) {
        arity(name, count, 2);
        PipelineExpressionType source = check(args.getFirst());
        if (!in(source, PipelineExpressionType.JSON, PipelineExpressionType.STRING, PipelineExpressionType.ANY)) {
            throw new PipelineConditionInvalidException("jsonPath needs JSON or text");
        }
        require(args.get(1), check(args.get(1)), PipelineExpressionType.STRING, "jsonPath needs a string path");
        return PipelineExpressionType.ANY;
    }

    private PipelineExpressionType sha256Type(String name, List<PipelineCompiledExpression.Node> args, int count) {
        arity(name, count, 1);
        require(args.getFirst(), check(args.getFirst()), PipelineExpressionType.STRING, "sha256 needs a string");
        return PipelineExpressionType.STRING;
    }

    private static boolean in(PipelineExpressionType type, PipelineExpressionType... allowed) {
        for (PipelineExpressionType candidate : allowed) {
            if (type == candidate) {
                return true;
            }
        }
        return false;
    }

    private PipelineExpressionType variable(List<String> path) {
        references.add(String.join(".", path));
        String root = path.getFirst();
        return switch (root) {
            case "params" -> parameterType(path);
            case "vars" -> varType(path);
            case "result", "outputs", "artifacts" -> resultType(path);
            case "stages" -> stageType(path);
            case "run" -> runType(path);
            case "system" -> systemType(path);
            case "matrix" -> matrixType(path);
            case "repeat" -> repeatType(path);
            default -> throw unknown(path);
        };
    }

    private PipelineExpressionType parameterType(List<String> path) {
        if (path.size() != 2) {
            throw unknown(path);
        }
        PipelineExpressionType type = scope.parameters().get(path.get(1));
        if (type == null) {
            throw new PipelineConditionInvalidException("unknown parameter reference '" + String.join(".", path) + "'");
        }
        return type;
    }

    private PipelineExpressionType varType(List<String> path) {
        if (path.size() < 2) {
            throw unknown(path);
        }
        return PipelineExpressionType.ANY;
    }

    private PipelineExpressionType resultType(List<String> path) {
        return path.size() == 1 ? PipelineExpressionType.JSON : PipelineExpressionType.ANY;
    }

    private PipelineExpressionType stageType(List<String> path) {
        if (path.size() < 3) {
            throw unknown(path);
        }
        PipelineExpressionScope.Stage stage = scope.stages().get(path.get(1));
        if (stage == null) {
            throw new PipelineConditionInvalidException(
                    "stage reference is not an upstream dependency: " + path.get(1));
        }
        return stageMemberType(path, stage);
    }

    private PipelineExpressionType stageMemberType(List<String> path, PipelineExpressionScope.Stage stage) {
        if (path.size() == 3 && path.get(2).equals("status")) {
            return stage.status();
        }
        if (path.size() == 3 && path.get(2).equals("attempt")) {
            return stage.attempt();
        }
        if (path.size() == 4 && path.get(2).equals("outputs")) {
            PipelineExpressionType type = stage.outputs().get(path.get(3));
            if (type == null) {
                throw new PipelineConditionInvalidException(
                        "unknown output reference '" + String.join(".", path) + "'");
            }
            return type;
        }
        throw unknown(path);
    }

    private PipelineExpressionType runType(List<String> path) {
        if (path.size() != 2) {
            throw unknown(path);
        }
        return switch (path.get(1)) {
            case "id", "trigger" -> PipelineExpressionType.STRING;
            case "chainDepth" -> PipelineExpressionType.NUMBER;
            default -> throw unknown(path);
        };
    }

    private PipelineExpressionType systemType(List<String> path) {
        if (path.size() != 2) {
            throw unknown(path);
        }
        return switch (path.get(1)) {
            case "now" -> PipelineExpressionType.NUMBER;
            case "timezone" -> PipelineExpressionType.STRING;
            default -> throw unknown(path);
        };
    }

    private PipelineExpressionType matrixType(List<String> path) {
        if (path.size() < 2 || !scope.matrixContext()) {
            throw unknown(path);
        }
        return PipelineExpressionType.ANY;
    }

    private PipelineExpressionType repeatType(List<String> path) {
        if (path.size() != 2 || !scope.repeatContext()) {
            throw unknown(path);
        }
        return switch (path.get(1)) {
            case "index" -> PipelineExpressionType.NUMBER;
            case "outputs" -> PipelineExpressionType.LIST;
            case "item" -> PipelineExpressionType.ANY;
            default -> throw unknown(path);
        };
    }

    private PipelineConditionInvalidException unknown(List<String> path) {
        return new PipelineConditionInvalidException("unknown condition reference '" + String.join(".", path) + "'");
    }

    private void require(
            PipelineCompiledExpression.Node node,
            PipelineExpressionType actual,
            PipelineExpressionType expected,
            String message) {
        if (actual != expected && actual != PipelineExpressionType.ANY) {
            throw new PipelineConditionInvalidException(message + "; got " + actual);
        }
    }

    private void arity(String name, int actual, int expected) {
        if (actual != expected) {
            throw new PipelineConditionInvalidException(name + " needs exactly " + expected + " argument(s)");
        }
    }

    private boolean compatible(PipelineExpressionType left, PipelineExpressionType right) {
        return left == right
                || left == PipelineExpressionType.ANY
                || right == PipelineExpressionType.ANY
                || left == PipelineExpressionType.NULL
                || right == PipelineExpressionType.NULL;
    }
}
