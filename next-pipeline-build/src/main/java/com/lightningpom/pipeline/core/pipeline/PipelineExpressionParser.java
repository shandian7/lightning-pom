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

import com.lightningpom.pipeline.core.pipeline.PipelineExpressionTokenizer.Token;
import com.lightningpom.pipeline.core.pipeline.PipelineExpressionTokenizer.TokenKind;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** Recursive-descent parser for the documented safe expression subset. */
final class PipelineExpressionParser {

    private static final int MAX_NODES = 1024;
    private static final int MAX_NESTING = 64;
    private static final Set<String> COMPARISON_OPERATORS = Set.of("<", ">", "<=", ">=");
    private static final Set<String> MULTIPLICATIVE_OPERATORS = Set.of("*", "/", "%");

    private final List<Token> tokens;
    private int index;
    private int nodes;

    private PipelineExpressionParser(List<Token> tokens) {
        this.tokens = tokens;
    }

    static PipelineCompiledExpression.Node parse(List<Token> tokens) {
        return new PipelineExpressionParser(tokens).parseRoot();
    }

    private PipelineCompiledExpression.Node parseRoot() {
        PipelineCompiledExpression.Node root = parseOr(0);
        Token end = current();
        if (end.kind() != TokenKind.EOF) {
            throw new PipelineConditionInvalidException(
                    "unexpected token '" + end.text() + "' at offset " + end.offset());
        }
        return root;
    }

    private PipelineCompiledExpression.Node parseOr(int depth) {
        PipelineCompiledExpression.Node node = parseAnd(depth + 1);
        while (match("||")) {
            node = binary("||", node, parseAnd(depth + 1));
        }
        return node;
    }

    private PipelineCompiledExpression.Node parseAnd(int depth) {
        PipelineCompiledExpression.Node node = parseEquality(depth + 1);
        while (match("&&")) {
            node = binary("&&", node, parseEquality(depth + 1));
        }
        return node;
    }

    private PipelineCompiledExpression.Node parseEquality(int depth) {
        PipelineCompiledExpression.Node node = parseComparison(depth + 1);
        while (current().text().equals("==") || current().text().equals("!=")) {
            String operator = current().text();
            index++;
            node = binary(operator, node, parseComparison(depth + 1));
        }
        return node;
    }

    private PipelineCompiledExpression.Node parseComparison(int depth) {
        PipelineCompiledExpression.Node node = parseAdditive(depth + 1);
        while (COMPARISON_OPERATORS.contains(current().text())) {
            String operator = current().text();
            index++;
            node = binary(operator, node, parseAdditive(depth + 1));
        }
        return node;
    }

    private PipelineCompiledExpression.Node parseAdditive(int depth) {
        PipelineCompiledExpression.Node node = parseMultiplicative(depth + 1);
        while (current().text().equals("+") || current().text().equals("-")) {
            String operator = current().text();
            index++;
            node = binary(operator, node, parseMultiplicative(depth + 1));
        }
        return node;
    }

    private PipelineCompiledExpression.Node parseMultiplicative(int depth) {
        PipelineCompiledExpression.Node node = parseUnary(depth + 1);
        while (MULTIPLICATIVE_OPERATORS.contains(current().text())) {
            String operator = current().text();
            index++;
            node = binary(operator, node, parseUnary(depth + 1));
        }
        return node;
    }

    private PipelineCompiledExpression.Node parseUnary(int depth) {
        if (match("!") || match("-")) {
            String operator = tokens.get(index - 1).text();
            return new PipelineCompiledExpression.Unary(operator, parseUnary(depth + 1));
        }
        return parsePrimary(depth + 1);
    }

    private PipelineCompiledExpression.Node parsePrimary(int depth) {
        depthCheck(depth);
        Token token = current();
        if (match("(")) {
            PipelineCompiledExpression.Node node = parseOr(depth + 1);
            require(")");
            return node;
        }
        if (token.kind() == TokenKind.NUMBER) {
            return literal(nextNumber(token));
        }
        if (token.kind() == TokenKind.STRING) {
            index++;
            return literal(token.text());
        }
        if (token.kind() == TokenKind.IDENTIFIER) {
            return parseIdentifier(token, depth);
        }
        if (match("[")) {
            return parseList(depth);
        }
        throw new PipelineConditionInvalidException("expected a value at offset " + token.offset());
    }

    private Object nextNumber(Token token) {
        index++;
        if (token.text().contains(".")) {
            return Double.valueOf(token.text());
        }
        return Long.valueOf(token.text());
    }

    private PipelineCompiledExpression.Node parseIdentifier(Token token, int depth) {
        index++;
        String name = token.text();
        if (name.equals("true") || name.equals("false")) {
            return literal(name.equals("true"));
        }
        if (name.equals("null")) {
            return new PipelineCompiledExpression.Literal(null, PipelineExpressionType.NULL);
        }
        if (match("(")) {
            return parseFunctionCall(name, depth);
        }
        return parseVariablePath(name);
    }

    private PipelineCompiledExpression.Node parseFunctionCall(String name, int depth) {
        List<PipelineCompiledExpression.Node> arguments = new ArrayList<>();
        if (!current().text().equals(")")) {
            do {
                arguments.add(parseOr(depth + 1));
            } while (match(","));
        }
        require(")");
        return node(new PipelineCompiledExpression.Function(name, List.copyOf(arguments)));
    }

    private PipelineCompiledExpression.Node parseVariablePath(String name) {
        List<String> path = new ArrayList<>();
        path.add(name);
        while (match(".")) {
            Token part = current();
            if (part.kind() != TokenKind.IDENTIFIER) {
                throw new PipelineConditionInvalidException("expected a name after '.' at offset " + part.offset());
            }
            index++;
            path.add(part.text());
        }
        return node(new PipelineCompiledExpression.Variable(List.copyOf(path)));
    }

    private PipelineCompiledExpression.Node parseList(int depth) {
        List<PipelineCompiledExpression.Node> items = new ArrayList<>();
        if (!current().text().equals("]")) {
            do {
                items.add(parseOr(depth + 1));
            } while (match(","));
        }
        require("]");
        return node(new PipelineCompiledExpression.ListValue(List.copyOf(items)));
    }

    private PipelineCompiledExpression.Node literal(Object value) {
        PipelineExpressionType type = value instanceof Boolean
                ? PipelineExpressionType.BOOLEAN
                : value instanceof Number ? PipelineExpressionType.NUMBER : PipelineExpressionType.STRING;
        return node(new PipelineCompiledExpression.Literal(value, type));
    }

    private PipelineCompiledExpression.Node binary(
            String operator, PipelineCompiledExpression.Node left, PipelineCompiledExpression.Node right) {
        return node(new PipelineCompiledExpression.Binary(operator, left, right));
    }

    private PipelineCompiledExpression.Node node(PipelineCompiledExpression.Node node) {
        if (++nodes > MAX_NODES) {
            throw new PipelineConditionInvalidException("condition expression has too many nodes");
        }
        return node;
    }

    private void depthCheck(int depth) {
        if (depth > MAX_NESTING) {
            throw new PipelineConditionInvalidException("condition expression is nested too deeply");
        }
    }

    private boolean match(String text) {
        if (!current().text().equals(text)) {
            return false;
        }
        index++;
        return true;
    }

    private void require(String text) {
        if (!match(text)) {
            Token token = current();
            throw new PipelineConditionInvalidException("expected '" + text + "' at offset " + token.offset());
        }
    }

    private Token current() {
        return tokens.get(index);
    }
}
