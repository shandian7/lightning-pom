package com.lightningpom.core.pipeline;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** Bounded evaluator for the compiled declarative expression subset. */
public final class PipelineExpressionEvaluator {

    private PipelineExpressionEvaluator() {}

    public static Object evaluate(
            PipelineCompiledExpression expression, Map<String, Object> context, Duration timeout) {
        if (expression == null || context == null) {
            throw new PipelineConditionInvalidException("expression and context are required");
        }
        long deadline = System.nanoTime() + timeout.toNanos();
        return evaluate(expression.root(), context, deadline);
    }

    private static Object evaluate(PipelineCompiledExpression.Node node, Map<String, Object> context, long deadline) {
        checkDeadline(deadline);
        if (node instanceof PipelineCompiledExpression.Literal literal) {
            return literal.value();
        }
        if (node instanceof PipelineCompiledExpression.Variable variable) {
            return variable(variable.path(), context);
        }
        if (node instanceof PipelineCompiledExpression.ListValue list) {
            List<Object> values = new ArrayList<>();
            for (PipelineCompiledExpression.Node item : list.items()) {
                values.add(evaluate(item, context, deadline));
            }
            return List.copyOf(values);
        }
        if (node instanceof PipelineCompiledExpression.Unary unary) {
            Object value = evaluate(unary.argument(), context, deadline);
            if (unary.operator().equals("!")) {
                return !(Boolean) value;
            }
            return -number(value);
        }
        if (node instanceof PipelineCompiledExpression.Binary binary) {
            return binary(binary, context, deadline);
        }
        if (node instanceof PipelineCompiledExpression.Function function) {
            return function(function, context, deadline);
        }
        throw new PipelineConditionInvalidException("unsupported expression node");
    }

    private static Object binary(PipelineCompiledExpression.Binary binary, Map<String, Object> context, long deadline) {
        Object left = evaluate(binary.left(), context, deadline);
        String operator = binary.operator();
        if (operator.equals("&&") && !(Boolean) left) {
            return false;
        }
        if (operator.equals("||") && (Boolean) left) {
            return true;
        }
        Object right = evaluate(binary.right(), context, deadline);
        return switch (operator) {
            case "&&" -> (Boolean) left && (Boolean) right;
            case "||" -> (Boolean) left || (Boolean) right;
            case "==" -> equal(left, right);
            case "!=" -> !equal(left, right);
            case "<" -> compare(left, right) < 0;
            case ">" -> compare(left, right) > 0;
            case "<=" -> compare(left, right) <= 0;
            case ">=" -> compare(left, right) >= 0;
            case "+" ->
                left instanceof String || right instanceof String
                        ? String.valueOf(left) + String.valueOf(right)
                        : number(left) + number(right);
            case "-" -> number(left) - number(right);
            case "*" -> number(left) * number(right);
            case "/" -> number(left) / number(right);
            case "%" -> number(left) % number(right);
            default -> throw new PipelineConditionInvalidException("unsupported operator " + operator);
        };
    }

    private static Object function(
            PipelineCompiledExpression.Function function, Map<String, Object> context, long deadline) {
        List<Object> args = new ArrayList<>();
        for (PipelineCompiledExpression.Node argument : function.arguments()) {
            args.add(evaluate(argument, context, deadline));
        }
        String name = function.name();
        return switch (name) {
            case "contains" -> ((String) args.get(0)).contains((String) args.get(1));
            case "startsWith" -> ((String) args.get(0)).startsWith((String) args.get(1));
            case "endsWith" -> ((String) args.get(0)).endsWith((String) args.get(1));
            case "matches" -> matches((String) args.get(0), (String) args.get(1), deadline);
            case "size" -> size(args.get(0));
            case "isEmpty" -> size(args.get(0)) == 0;
            case "coalesce" -> coalesce(args);
            case "toNumber" -> number(args.get(0));
            case "toString" -> String.valueOf(args.get(0));
            case "jsonPath" -> jsonPath(args.get(0), (String) args.get(1));
            case "sha256" -> sha256((String) args.get(0));
            default -> throw new PipelineConditionInvalidException("unknown condition function " + name);
        };
    }

    private static Object variable(List<String> path, Map<String, Object> context) {
        Object value = context;
        for (String part : path) {
            if (value instanceof Map<?, ?> map) {
                value = map.get(part);
            } else {
                value = null;
            }
            if (value == null) {
                return null;
            }
        }
        return value;
    }

    private static boolean equal(Object left, Object right) {
        if (left == null || right == null) {
            return left == right;
        }
        if (left instanceof Number && right instanceof Number) {
            return number(left) == number(right);
        }
        return left.equals(right);
    }

    private static int compare(Object left, Object right) {
        if (left instanceof Number && right instanceof Number) {
            return Double.compare(number(left), number(right));
        }
        if (left instanceof String && right instanceof String) {
            return ((String) left).compareTo((String) right);
        }
        throw new PipelineConditionInvalidException("values are not comparable");
    }

    private static double number(Object value) {
        if (value instanceof Number number) {
            return number.doubleValue();
        }
        if (value instanceof String text) {
            try {
                return new BigDecimal(text).doubleValue();
            } catch (NumberFormatException invalid) {
                throw new PipelineConditionInvalidException("value is not numeric");
            }
        }
        throw new PipelineConditionInvalidException("value is not numeric");
    }

    private static int size(Object value) {
        if (value instanceof String text) {
            return text.length();
        }
        if (value instanceof Map<?, ?> map) {
            return map.size();
        }
        if (value instanceof List<?> list) {
            return list.size();
        }
        throw new PipelineConditionInvalidException("value has no size");
    }

    private static Object coalesce(List<Object> values) {
        for (Object value : values) {
            if (value != null) {
                return value;
            }
        }
        return null;
    }

    private static boolean matches(String value, String regex, long deadline) {
        PipelineExpressionCompiler.validateRegex(regex);
        checkDeadline(deadline);
        boolean result = Pattern.compile(regex).matcher(value).find();
        checkDeadline(deadline);
        return result;
    }

    private static Object jsonPath(Object value, String path) {
        if ("$".equals(path)) {
            return value;
        }
        Object current = value;
        int index = 1;
        while (index < path.length()) {
            if (path.charAt(index) == '.') {
                int start = ++index;
                while (index < path.length() && path.charAt(index) != '.' && path.charAt(index) != '[') {
                    index++;
                }
                current = child(current, path.substring(start, index));
            } else if (path.charAt(index) == '[') {
                int end = path.indexOf(']', index);
                if (end < 0) {
                    throw new PipelineConditionInvalidException("jsonPath is malformed");
                }
                String key = path.substring(index + 1, end).trim();
                if ((key.startsWith("'") && key.endsWith("'")) || (key.startsWith("\"") && key.endsWith("\""))) {
                    current = child(current, key.substring(1, key.length() - 1));
                } else {
                    current = current instanceof List<?> list ? list.get(Integer.parseInt(key)) : null;
                }
                index = end + 1;
            } else {
                throw new PipelineConditionInvalidException("jsonPath is malformed");
            }
        }
        return current;
    }

    private static Object child(Object value, String key) {
        return value instanceof Map<?, ?> map ? map.get(key) : null;
    }

    private static String sha256(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder out = new StringBuilder(64);
            for (byte item : digest) {
                out.append(String.format("%02x", item));
            }
            return out.toString();
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }

    private static void checkDeadline(long deadline) {
        if (System.nanoTime() > deadline) {
            throw new PipelineConditionInvalidException("condition evaluation timed out");
        }
    }
}
