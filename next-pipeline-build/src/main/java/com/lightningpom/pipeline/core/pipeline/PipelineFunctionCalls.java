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

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** Built-in condition function dispatch for {@link PipelineExpressionEvaluator}. */
final class PipelineFunctionCalls {

    private PipelineFunctionCalls() {}

    static Object apply(PipelineCompiledExpression.Function function, Map<String, Object> context, long deadline) {
        List<Object> args = function.arguments().stream()
                .map(argument -> PipelineExpressionEvaluator.evaluateNode(argument, context, deadline))
                .toList();
        String name = function.name();
        return switch (name) {
            case "contains", "startsWith", "endsWith", "matches", "jsonPath", "toString" ->
                textFunction(name, args, deadline);
            default -> valueFunction(name, args);
        };
    }

    private static Object textFunction(String name, List<Object> args, long deadline) {
        return switch (name) {
            case "contains" -> ((String) args.getFirst()).contains((String) args.get(1));
            case "startsWith" -> ((String) args.getFirst()).startsWith((String) args.get(1));
            case "endsWith" -> ((String) args.getFirst()).endsWith((String) args.get(1));
            case "matches" -> matches((String) args.getFirst(), (String) args.get(1), deadline);
            case "jsonPath" -> PipelineJsonPath.apply(args.getFirst(), (String) args.get(1));
            case "toString" -> String.valueOf(args.getFirst());
            default -> throw new PipelineConditionInvalidException("unknown condition function " + name);
        };
    }

    private static Object valueFunction(String name, List<Object> args) {
        return switch (name) {
            case "size" -> PipelineScalarValues.size(args.getFirst());
            case "isEmpty" -> PipelineScalarValues.size(args.getFirst()) == 0;
            case "coalesce" -> coalesce(args);
            case "isAvailable", "isSet" -> args.getFirst() != null;
            case "toNumber" -> PipelineScalarValues.number(args.getFirst());
            case "sha256" -> sha256((String) args.getFirst());
            default -> throw new PipelineConditionInvalidException("unknown condition function " + name);
        };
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
        PipelineRegexValidator.validateRegex(regex);
        PipelineExpressionEvaluator.checkDeadline(deadline);
        boolean result = Pattern.compile(regex).matcher(value).find();
        PipelineExpressionEvaluator.checkDeadline(deadline);
        return result;
    }

    private static String sha256(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }
}
