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

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** Tokenizes the documented safe expression subset for {@link PipelineExpressionParser}. */
final class PipelineExpressionTokenizer {

    private static final int MAX_TOKENS = 1024;
    private static final Set<String> TWO_CHAR_OPERATORS = Set.of("==", "!=", ">=", "<=", "&&", "||");

    private PipelineExpressionTokenizer() {}

    static List<Token> tokenize(String source) {
        List<Token> out = new ArrayList<>();
        int index = 0;
        while (index < source.length()) {
            char current = source.charAt(index);
            if (Character.isWhitespace(current)) {
                index++;
                continue;
            }
            if (Character.isLetter(current) || current == '_') {
                index = scanIdentifier(source, index, out);
            } else if (Character.isDigit(current)) {
                index = scanNumber(source, index, out);
            } else if (current == '\'' || current == '"') {
                index = scanString(source, index, out);
            } else {
                index = scanOperator(source, index, out);
            }
            if (out.size() > MAX_TOKENS) {
                throw new PipelineConditionInvalidException("condition expression has too many tokens");
            }
        }
        out.add(new Token(TokenKind.EOF, "", source.length()));
        return List.copyOf(out);
    }

    private static int scanIdentifier(String source, int index, List<Token> out) {
        int start = index++;
        boolean propertyName = !out.isEmpty() && out.getLast().text().equals(".");
        while (index < source.length()
                && (Character.isLetterOrDigit(source.charAt(index))
                        || source.charAt(index) == '_'
                        || (propertyName && source.charAt(index) == '-'))) {
            index++;
        }
        out.add(new Token(TokenKind.IDENTIFIER, source.substring(start, index), start));
        return index;
    }

    private static int scanNumber(String source, int index, List<Token> out) {
        int start = index++;
        while (index < source.length() && Character.isDigit(source.charAt(index))) {
            index++;
        }
        if (index < source.length() && source.charAt(index) == '.') {
            index++;
            while (index < source.length() && Character.isDigit(source.charAt(index))) {
                index++;
            }
        }
        out.add(new Token(TokenKind.NUMBER, source.substring(start, index), start));
        return index;
    }

    private static int scanString(String source, int index, List<Token> out) {
        int start = index;
        char quote = source.charAt(index++);
        StringBuilder value = new StringBuilder();
        boolean closed = false;
        while (index < source.length()) {
            char item = source.charAt(index++);
            if (item == quote) {
                closed = true;
                break;
            }
            if (item == '\\') {
                if (index >= source.length()) {
                    break;
                }
                char escaped = source.charAt(index++);
                value.append(unescape(escaped));
            } else {
                value.append(item);
            }
        }
        if (!closed) {
            throw new PipelineConditionInvalidException(
                    "unterminated string literal at offset " + start + " in '" + source + "'");
        }
        out.add(new Token(TokenKind.STRING, value.toString(), start));
        return index;
    }

    private static char unescape(char escaped) {
        return switch (escaped) {
            case 'n' -> '\n';
            case 'r' -> '\r';
            case 't' -> '\t';
            case 'b' -> '\b';
            case 'f' -> '\f';
            default -> escaped;
        };
    }

    private static int scanOperator(String source, int index, List<Token> out) {
        String pair = index + 1 < source.length() ? source.substring(index, index + 2) : "";
        if (TWO_CHAR_OPERATORS.contains(pair)) {
            out.add(new Token(TokenKind.OPERATOR, pair, index));
            return index + 2;
        }
        char current = source.charAt(index);
        if ("()+-*/%!<>[],.".indexOf(current) >= 0) {
            out.add(new Token(TokenKind.OPERATOR, String.valueOf(current), index));
            return index + 1;
        }
        throw new PipelineConditionInvalidException(
                "unsupported token '" + current + "' at offset " + index + " in '" + source + "'");
    }

    enum TokenKind {
        IDENTIFIER,
        NUMBER,
        STRING,
        OPERATOR,
        EOF
    }

    record Token(TokenKind kind, String text, int offset) {}
}
