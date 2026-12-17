package com.lightningpom.core.pipeline;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/** Compiles the documented safe expression subset without code loading, I/O or reflection. */
public final class PipelineExpressionCompiler {

    public static final int MAX_EXPRESSION_BYTES = 4 * 1024;
    private static final int MAX_TOKENS = 1024;
    private static final int MAX_NESTING = 64;

    private PipelineExpressionCompiler() {}

    public static PipelineCompiledExpression compile(String source, PipelineExpressionScope scope) {
        return compile(source, scope, false);
    }

    public static PipelineCompiledExpression compileMapping(String source, PipelineExpressionScope scope) {
        return compile(source, scope, true);
    }

    private static PipelineCompiledExpression compile(
            String source, PipelineExpressionScope scope, boolean allowSecret) {
        if (source == null || source.isBlank()) {
            throw new PipelineConditionInvalidException("condition expression is required");
        }
        if (source.getBytes(StandardCharsets.UTF_8).length > MAX_EXPRESSION_BYTES) {
            throw new PipelineConditionInvalidException("condition expression exceeds 4 KiB");
        }
        List<Token> tokens = tokenize(source);
        Parser parser = new Parser(tokens);
        PipelineCompiledExpression.Node root = parser.parse();
        TypeChecker checker =
                new TypeChecker(scope == null ? new PipelineExpressionScope(null, null, false, false) : scope);
        PipelineExpressionType type = checker.check(root);
        if (type == PipelineExpressionType.SECRET && !allowSecret) {
            throw new PipelineConditionInvalidException(
                    "secret values may only be checked for null or with isAvailable(...)");
        }
        return new PipelineCompiledExpression(source, type, checker.references(), root);
    }

    private static List<Token> tokenize(String source) {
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
                value.append(
                        switch (escaped) {
                            case 'n' -> '\n';
                            case 'r' -> '\r';
                            case 't' -> '\t';
                            case 'b' -> '\b';
                            case 'f' -> '\f';
                            default -> escaped;
                        });
            } else {
                value.append(item);
            }
        }
        if (!closed) {
            throw invalid(source, start, "unterminated string literal");
        }
        out.add(new Token(TokenKind.STRING, value.toString(), start));
        return index;
    }

    private static int scanOperator(String source, int index, List<Token> out) {
        String pair = index + 1 < source.length() ? source.substring(index, index + 2) : "";
        if (Set.of("==", "!=", ">=", "<=", "&&", "||").contains(pair)) {
            out.add(new Token(TokenKind.OPERATOR, pair, index));
            return index + 2;
        }
        char current = source.charAt(index);
        if ("()+-*/%!<>[],.".indexOf(current) >= 0) {
            out.add(new Token(TokenKind.OPERATOR, String.valueOf(current), index));
            return index + 1;
        }
        throw invalid(source, index, "unsupported token '" + current + "'");
    }

    static void validateRegex(String regex) {
        if (regex == null || regex.length() > 256 || regex.contains("(?")) {
            throw new PipelineConditionInvalidException("matches pattern is outside the safe subset");
        }
        try {
            Pattern.compile(regex);
        } catch (PatternSyntaxException invalid) {
            throw new PipelineConditionInvalidException("matches pattern is invalid: " + invalid.getDescription());
        }
        ArrayDeque<Integer> groups = new ArrayDeque<>();
        int variable = 0;
        boolean inClass = false;
        for (int index = 0; index < regex.length(); index++) {
            char current = regex.charAt(index);
            if (current == '\\') {
                if (index + 1 >= regex.length()) {
                    throw new PipelineConditionInvalidException("matches pattern is malformed");
                }
                char escaped = regex.charAt(++index);
                if (escaped >= '1' && escaped <= '9') {
                    throw new PipelineConditionInvalidException("matches backreferences are not allowed");
                }
                continue;
            }
            if (current == '[') {
                inClass = true;
                continue;
            }
            if (current == ']' && inClass) {
                inClass = false;
                continue;
            }
            if (inClass) {
                continue;
            }
            if (current == '(') {
                groups.push(index);
            } else if (current == ')' && !groups.isEmpty()) {
                int open = groups.pop();
                int next = index + 1;
                boolean repeated = next < regex.length() && "*+?{".indexOf(regex.charAt(next)) >= 0;
                if (repeated && hasRegexRisk(regex.substring(open + 1, index))) {
                    throw new PipelineConditionInvalidException(
                            "matches nested or ambiguous repetition is not allowed");
                }
            } else if ("*+?".indexOf(current) >= 0) {
                variable++;
            } else if (current == '{') {
                int end = regex.indexOf('}', index + 1);
                if (end < 0) {
                    throw new PipelineConditionInvalidException("matches pattern is malformed");
                }
                String repeat = regex.substring(index + 1, end);
                int comma = repeat.indexOf(',');
                try {
                    int minimum = Integer.parseInt(comma < 0 ? repeat : repeat.substring(0, comma));
                    boolean openEnded =
                            comma >= 0 && repeat.substring(comma + 1).isEmpty();
                    int maximum = openEnded
                            ? Integer.MAX_VALUE
                            : comma < 0 ? minimum : Integer.parseInt(repeat.substring(comma + 1));
                    if (minimum < 0 || maximum < minimum || (!openEnded && maximum > 1000)) {
                        throw new PipelineConditionInvalidException("matches repetition is outside the safe subset");
                    }
                    if (openEnded || maximum > minimum) {
                        variable++;
                    }
                } catch (NumberFormatException _) {
                    throw new PipelineConditionInvalidException("matches repetition is invalid");
                }
                index = end;
            }
        }
        if (!groups.isEmpty() || variable > 1) {
            throw new PipelineConditionInvalidException("matches pattern is outside the safe subset");
        }
    }

    private static boolean hasRegexRisk(String value) {
        boolean inClass = false;
        for (int index = 0; index < value.length(); index++) {
            char current = value.charAt(index);
            if (current == '\\') {
                index++;
            } else if (current == '[') {
                inClass = true;
            } else if (current == ']') {
                inClass = false;
            } else if (!inClass && "*+?|{".indexOf(current) >= 0) {
                return true;
            }
        }
        return false;
    }

    private static PipelineConditionInvalidException invalid(String source, int offset, String message) {
        return new PipelineConditionInvalidException(message + " at offset " + offset + " in '" + source + "'");
    }

    private enum TokenKind {
        IDENTIFIER,
        NUMBER,
        STRING,
        OPERATOR,
        EOF
    }

    private record Token(TokenKind kind, String text, int offset) {}

    private static final class Parser {
        private final List<Token> tokens;
        private int index;
        private int nodes;

        private Parser(List<Token> tokens) {
            this.tokens = tokens;
        }

        private PipelineCompiledExpression.Node parse() {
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
            while (Set.of("<", ">", "<=", ">=").contains(current().text())) {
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
            while (Set.of("*", "/", "%").contains(current().text())) {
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
                index++;
                Object number;
                if (token.text().contains(".")) {
                    number = Double.valueOf(token.text());
                } else {
                    number = Long.valueOf(token.text());
                }
                return literal(number);
            }
            if (token.kind() == TokenKind.STRING) {
                index++;
                return literal(token.text());
            }
            if (token.kind() == TokenKind.IDENTIFIER) {
                index++;
                String name = token.text();
                if (name.equals("true") || name.equals("false")) {
                    return literal(name.equals("true"));
                }
                if (name.equals("null")) {
                    return new PipelineCompiledExpression.Literal(null, PipelineExpressionType.NULL);
                }
                if (match("(")) {
                    List<PipelineCompiledExpression.Node> arguments = new ArrayList<>();
                    if (!current().text().equals(")")) {
                        do {
                            arguments.add(parseOr(depth + 1));
                        } while (match(","));
                    }
                    require(")");
                    return node(new PipelineCompiledExpression.Function(name, List.copyOf(arguments)));
                }
                List<String> path = new ArrayList<>();
                path.add(name);
                while (match(".")) {
                    Token part = current();
                    if (part.kind() != TokenKind.IDENTIFIER) {
                        throw new PipelineConditionInvalidException(
                                "expected a name after '.' at offset " + part.offset());
                    }
                    index++;
                    path.add(part.text());
                }
                return node(new PipelineCompiledExpression.Variable(List.copyOf(path)));
            }
            if (match("[")) {
                List<PipelineCompiledExpression.Node> items = new ArrayList<>();
                if (!current().text().equals("]")) {
                    do {
                        items.add(parseOr(depth + 1));
                    } while (match(","));
                }
                require("]");
                return node(new PipelineCompiledExpression.ListValue(List.copyOf(items)));
            }
            throw new PipelineConditionInvalidException("expected a value at offset " + token.offset());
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
            if (++nodes > MAX_TOKENS) {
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

    private static final class TypeChecker {
        private final PipelineExpressionScope scope;
        private final Set<String> references = new LinkedHashSet<>();

        private TypeChecker(PipelineExpressionScope scope) {
            this.scope = scope;
        }

        private PipelineExpressionType check(PipelineCompiledExpression.Node node) {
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
                PipelineExpressionType argument = check(unary.argument());
                if (unary.operator().equals("!")) {
                    require(
                            unary.argument(),
                            argument,
                            PipelineExpressionType.BOOLEAN,
                            "logical negation needs a boolean");
                    return PipelineExpressionType.BOOLEAN;
                }
                require(unary.argument(), argument, PipelineExpressionType.NUMBER, "numeric negation needs a number");
                return PipelineExpressionType.NUMBER;
            }
            if (node instanceof PipelineCompiledExpression.Binary binary) {
                return binary(binary);
            }
            if (node instanceof PipelineCompiledExpression.Function function) {
                return function(function);
            }
            throw new PipelineConditionInvalidException("unsupported expression node");
        }

        private PipelineExpressionType binary(PipelineCompiledExpression.Binary binary) {
            PipelineExpressionType left = check(binary.left());
            PipelineExpressionType right = check(binary.right());
            String operator = binary.operator();
            if (operator.equals("&&") || operator.equals("||")) {
                require(binary.left(), left, PipelineExpressionType.BOOLEAN, "logical operators need booleans");
                require(binary.right(), right, PipelineExpressionType.BOOLEAN, "logical operators need booleans");
                return PipelineExpressionType.BOOLEAN;
            }
            if (operator.equals("==") || operator.equals("!=")) {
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
            if (Set.of("<", ">", "<=", ">=").contains(operator)) {
                boolean numeric = left == PipelineExpressionType.NUMBER && right == PipelineExpressionType.NUMBER;
                boolean textual = left == PipelineExpressionType.STRING && right == PipelineExpressionType.STRING;
                if (!numeric && !textual) {
                    throw new PipelineConditionInvalidException("comparison needs two numbers or two strings");
                }
                return PipelineExpressionType.BOOLEAN;
            }
            if (operator.equals("+")
                    && ((left == PipelineExpressionType.STRING && right == PipelineExpressionType.STRING)
                            || (left == PipelineExpressionType.ANY && right == PipelineExpressionType.ANY))) {
                return PipelineExpressionType.STRING;
            }
            require(binary.left(), left, PipelineExpressionType.NUMBER, "arithmetic needs numbers");
            require(binary.right(), right, PipelineExpressionType.NUMBER, "arithmetic needs numbers");
            return PipelineExpressionType.NUMBER;
        }

        private PipelineExpressionType function(PipelineCompiledExpression.Function function) {
            String name = function.name();
            List<PipelineCompiledExpression.Node> args = function.arguments();
            int count = args.size();
            return switch (name) {
                case "coalesce" -> coalesceType(args, count);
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

        private PipelineExpressionType coalesceType(List<PipelineCompiledExpression.Node> args, int count) {
            if (count < 1) {
                throw new PipelineConditionInvalidException("coalesce needs at least one argument");
            }
            PipelineExpressionType result = PipelineExpressionType.NULL;
            for (PipelineCompiledExpression.Node argument : args) {
                PipelineExpressionType type = check(argument);
                if (type != PipelineExpressionType.NULL) {
                    if (result != PipelineExpressionType.NULL
                            && result != type
                            && result != PipelineExpressionType.ANY
                            && type != PipelineExpressionType.ANY) {
                        throw new PipelineConditionInvalidException("coalesce arguments have incompatible types");
                    }
                    result = result == PipelineExpressionType.ANY ? result : type;
                }
            }
            return result;
        }

        private PipelineExpressionType stringPredicateType(
                String name, List<PipelineCompiledExpression.Node> args, int count) {
            arity(name, count, 2);
            require(args.getFirst(), check(args.getFirst()), PipelineExpressionType.STRING, name + " needs strings");
            require(args.get(1), check(args.get(1)), PipelineExpressionType.STRING, name + " needs strings");
            if (name.equals("matches")
                    && args.get(1) instanceof PipelineCompiledExpression.Literal literal
                    && literal.value() instanceof String regex) {
                validateRegex(regex);
            }
            return PipelineExpressionType.BOOLEAN;
        }

        private PipelineExpressionType sizeOrEmptinessType(
                String name, List<PipelineCompiledExpression.Node> args, int count) {
            arity(name, count, 1);
            PipelineExpressionType type = check(args.getFirst());
            if (!Set.of(
                            PipelineExpressionType.STRING,
                            PipelineExpressionType.LIST,
                            PipelineExpressionType.JSON,
                            PipelineExpressionType.ANY)
                    .contains(type)) {
                throw new PipelineConditionInvalidException(name + " needs a string, list or JSON value");
            }
            return name.equals("size") ? PipelineExpressionType.NUMBER : PipelineExpressionType.BOOLEAN;
        }

        private PipelineExpressionType toNumberType(
                String name, List<PipelineCompiledExpression.Node> args, int count) {
            arity(name, count, 1);
            PipelineExpressionType type = check(args.getFirst());
            if (!Set.of(
                            PipelineExpressionType.STRING,
                            PipelineExpressionType.NUMBER,
                            PipelineExpressionType.BOOLEAN,
                            PipelineExpressionType.ANY)
                    .contains(type)) {
                throw new PipelineConditionInvalidException("toNumber cannot read this value type");
            }
            return PipelineExpressionType.NUMBER;
        }

        private PipelineExpressionType availabilityType(
                String name, List<PipelineCompiledExpression.Node> args, int count) {
            arity(name, count, 1);
            PipelineExpressionType type = check(args.getFirst());
            if (!Set.of(PipelineExpressionType.SECRET, PipelineExpressionType.ANY, PipelineExpressionType.NULL)
                    .contains(type)) {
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

        private PipelineExpressionType jsonPathType(
                String name, List<PipelineCompiledExpression.Node> args, int count) {
            arity(name, count, 2);
            PipelineExpressionType source = check(args.getFirst());
            if (!Set.of(PipelineExpressionType.JSON, PipelineExpressionType.STRING, PipelineExpressionType.ANY)
                    .contains(source)) {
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

        private PipelineExpressionType variable(List<String> path) {
            String root = path.getFirst();
            references.add(String.join(".", path));
            if (root.equals("params") && path.size() == 2) {
                PipelineExpressionType type = scope.parameters().get(path.get(1));
                if (type == null) {
                    throw new PipelineConditionInvalidException(
                            "unknown parameter reference '" + String.join(".", path) + "'");
                }
                return type;
            }
            if (root.equals("vars") && path.size() >= 2) {
                return PipelineExpressionType.ANY;
            }
            if ((root.equals("result") || root.equals("outputs") || root.equals("artifacts")) && path.size() == 1) {
                return PipelineExpressionType.JSON;
            }
            if ((root.equals("result") || root.equals("outputs") || root.equals("artifacts")) && path.size() >= 2) {
                return PipelineExpressionType.ANY;
            }
            if (root.equals("stages") && path.size() >= 3) {
                PipelineExpressionScope.Stage stage = scope.stages().get(path.get(1));
                if (stage == null) {
                    throw new PipelineConditionInvalidException(
                            "stage reference is not an upstream dependency: " + path.get(1));
                }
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
            }
            if (root.equals("run") && path.size() == 2) {
                return switch (path.get(1)) {
                    case "id", "trigger" -> PipelineExpressionType.STRING;
                    case "chainDepth" -> PipelineExpressionType.NUMBER;
                    default -> throw unknown(path);
                };
            }
            if (root.equals("system") && path.size() == 2) {
                return switch (path.get(1)) {
                    case "now" -> PipelineExpressionType.NUMBER;
                    case "timezone" -> PipelineExpressionType.STRING;
                    default -> throw unknown(path);
                };
            }
            if (root.equals("matrix") && path.size() >= 2 && scope.matrixContext()) {
                return PipelineExpressionType.ANY;
            }
            if (root.equals("repeat") && path.size() == 2 && scope.repeatContext()) {
                return switch (path.get(1)) {
                    case "index" -> PipelineExpressionType.NUMBER;
                    case "outputs" -> PipelineExpressionType.LIST;
                    case "item" -> PipelineExpressionType.ANY;
                    default -> throw unknown(path);
                };
            }
            throw unknown(path);
        }

        private PipelineConditionInvalidException unknown(List<String> path) {
            return new PipelineConditionInvalidException(
                    "unknown condition reference '" + String.join(".", path) + "'");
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

        private Set<String> references() {
            return references;
        }
    }
}
