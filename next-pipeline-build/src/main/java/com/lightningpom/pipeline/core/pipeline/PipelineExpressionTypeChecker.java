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
import java.util.Map;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.Function;

/** Type-checks a parsed pipeline expression and collects the references it reads. */
final class PipelineExpressionTypeChecker {

    private static final Map<String, BiFunction<PipelineExpressionTypeChecker, List<String>, PipelineExpressionType>>
            ROOTS = Map.ofEntries(
                    Map.entry("params", PipelineExpressionTypeChecker::parameterType),
                    Map.entry("vars", PipelineExpressionTypeChecker::varType),
                    Map.entry("result", PipelineExpressionTypeChecker::resultType),
                    Map.entry("outputs", PipelineExpressionTypeChecker::resultType),
                    Map.entry("artifacts", PipelineExpressionTypeChecker::resultType),
                    Map.entry("stages", PipelineExpressionTypeChecker::stageType),
                    Map.entry("run", PipelineExpressionTypeChecker::runType),
                    Map.entry("system", PipelineExpressionTypeChecker::systemType),
                    Map.entry("matrix", PipelineExpressionTypeChecker::matrixType),
                    Map.entry("repeat", PipelineExpressionTypeChecker::repeatType));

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
            require(argument, PipelineExpressionType.BOOLEAN, "logical negation needs a boolean");
            return PipelineExpressionType.BOOLEAN;
        }
        require(argument, PipelineExpressionType.NUMBER, "numeric negation needs a number");
        return PipelineExpressionType.NUMBER;
    }

    private PipelineExpressionType binary(PipelineCompiledExpression.Binary binary) {
        PipelineExpressionType left = check(binary.left());
        PipelineExpressionType right = check(binary.right());
        BiFunction<PipelineExpressionTypeChecker, PipelineExpressionRules.Types, PipelineExpressionType> operator =
                PipelineExpressionRules.OPERATORS.get(binary.operator());
        if (operator == null) {
            require(left, PipelineExpressionType.NUMBER, "arithmetic needs numbers");
            require(right, PipelineExpressionType.NUMBER, "arithmetic needs numbers");
            return PipelineExpressionType.NUMBER;
        }
        return operator.apply(this, new PipelineExpressionRules.Types(left, right));
    }

    private PipelineExpressionType function(PipelineCompiledExpression.Function function) {
        BiFunction<PipelineExpressionTypeChecker, PipelineExpressionRules.Call, PipelineExpressionType> handler =
                PipelineExpressionRules.FUNCTIONS.get(function.name());
        if (handler == null) {
            throw new PipelineConditionInvalidException("unknown condition function '" + function.name() + "'");
        }
        return handler.apply(this, new PipelineExpressionRules.Call(function.name(), function.arguments()));
    }

    private PipelineExpressionType variable(List<String> path) {
        references.add(String.join(".", path));
        BiFunction<PipelineExpressionTypeChecker, List<String>, PipelineExpressionType> root =
                ROOTS.get(path.getFirst());
        if (root == null) {
            throw unknown(path);
        }
        return root.apply(this, path);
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
        if (path.size() == 3) {
            Function<PipelineExpressionScope.Stage, PipelineExpressionType> member =
                    PipelineExpressionRules.STAGE_MEMBERS.get(path.get(2));
            if (member != null) {
                return member.apply(stage);
            }
        } else if (path.size() == 4 && "outputs".equals(path.get(2))) {
            PipelineExpressionType type = stage.outputs().get(path.get(3));
            if (type != null) {
                return type;
            }
            throw new PipelineConditionInvalidException("unknown output reference '" + String.join(".", path) + "'");
        }
        throw unknown(path);
    }

    private PipelineExpressionType runType(List<String> path) {
        if (path.size() != 2) {
            throw unknown(path);
        }
        return memberType(PipelineExpressionRules.RUN_MEMBERS, path.get(1), path);
    }

    private PipelineExpressionType systemType(List<String> path) {
        if (path.size() != 2) {
            throw unknown(path);
        }
        return memberType(PipelineExpressionRules.SYSTEM_MEMBERS, path.get(1), path);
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
        return memberType(PipelineExpressionRules.REPEAT_MEMBERS, path.get(1), path);
    }

    private static PipelineExpressionType memberType(
            Map<String, PipelineExpressionType> members, String name, List<String> path) {
        PipelineExpressionType type = members.get(name);
        if (type == null) {
            throw unknown(path);
        }
        return type;
    }

    private static PipelineConditionInvalidException unknown(List<String> path) {
        return new PipelineConditionInvalidException("unknown condition reference '" + String.join(".", path) + "'");
    }

    void require(PipelineExpressionType actual, PipelineExpressionType expected, String message) {
        if (actual != expected && actual != PipelineExpressionType.ANY) {
            throw new PipelineConditionInvalidException(message + "; got " + actual);
        }
    }

    void arity(String name, int actual, int expected) {
        if (actual != expected) {
            throw new PipelineConditionInvalidException(name + " needs exactly " + expected + " argument(s)");
        }
    }
}
