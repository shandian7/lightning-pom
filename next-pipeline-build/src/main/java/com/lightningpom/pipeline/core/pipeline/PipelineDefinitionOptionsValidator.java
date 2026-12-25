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

import com.lightningpom.core.pipeline.PipelineConcurrency;
import com.lightningpom.core.pipeline.PipelineDefinitionOptions;
import com.lightningpom.core.pipeline.PipelineLimitExceededException;
import com.lightningpom.core.pipeline.PipelineParameter;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Validates a v2 definition's options, parameters and concurrency settings. */
final class PipelineDefinitionOptionsValidator {

    private static final Pattern PARAMETER_REFERENCE = Pattern.compile("\\$\\{params\\.([A-Za-z_][A-Za-z0-9_]*)\\}");
    private static final Pattern PARAMETER_NAME = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");
    private static final int MAX_ENUM_VALUE_LENGTH = 4096;
    private static final int MAX_TEXT_BYTES = 64 * 1024;
    private static final int MAX_JSON_BYTES = 256 * 1024;

    private PipelineDefinitionOptionsValidator() {}

    static void validate(PipelineDefinitionOptions options) {
        validateLimits(options);
        Set<String> parameterNames = validateParameters(options);
        validateConcurrency(options.concurrency(), parameterNames);
    }

    static Map<String, PipelineExpressionType> parameterTypes(PipelineDefinitionOptions options) {
        Map<String, PipelineExpressionType> types = new HashMap<>();
        for (PipelineParameter parameter : options.parameters()) {
            types.put(parameter.name(), expressionType(parameter.type()));
        }
        return Map.copyOf(types);
    }

    private static PipelineExpressionType expressionType(PipelineParameter.Type type) {
        return switch (type) {
            case STRING -> PipelineExpressionType.STRING;
            case NUMBER -> PipelineExpressionType.NUMBER;
            case BOOLEAN -> PipelineExpressionType.BOOLEAN;
            case JSON -> PipelineExpressionType.JSON;
            case SECRET -> PipelineExpressionType.SECRET;
        };
    }

    private static void validateLimits(PipelineDefinitionOptions options) {
        if (options.maxParallelStages() < 1 || options.maxParallelStages() > 64) {
            throw new PipelineLimitExceededException("maxParallelStages must be between 1 and 64");
        }
        if (options.maxParallelInstances() < 1 || options.maxParallelInstances() > 500) {
            throw new PipelineLimitExceededException("maxParallelInstances must be between 1 and 500");
        }
        if (!PipelineGraphLimits.FAILURE_POLICIES.contains(options.defaultFailurePolicy())) {
            throw new PipelineGraphInvalidException(
                    "v2 defaultFailurePolicy must be STOP_PIPELINE, STOP_BRANCH or CONTINUE");
        }
        if (options.runTimeoutSeconds() < 60 || options.runTimeoutSeconds() > 604800) {
            throw new PipelineLimitExceededException("runTimeoutSeconds must be between 60 and 604800");
        }
        if (options.parameters().size() > PipelineGraphLimits.MAX_PARAMETERS) {
            throw new PipelineLimitExceededException("a pipeline has at most 50 parameters");
        }
    }

    private static Set<String> validateParameters(PipelineDefinitionOptions options) {
        Set<String> parameterNames = new HashSet<>();
        for (PipelineParameter parameter : options.parameters()) {
            validateParameter(parameter, parameterNames);
        }
        return parameterNames;
    }

    private static void validateParameter(PipelineParameter parameter, Set<String> parameterNames) {
        if (parameter.name() == null
                || !PARAMETER_NAME.matcher(parameter.name()).matches()
                || !parameterNames.add(parameter.name())) {
            throw new PipelineGraphInvalidException("parameter names must be unique identifiers");
        }
        if (parameter.type() == PipelineParameter.Type.SECRET && parameter.defaultValue() != null) {
            throw new PipelineGraphInvalidException("SECRET parameters cannot declare a default value");
        }
        if (parameter.required() && parameter.defaultValue() != null) {
            throw new PipelineGraphInvalidException("a required parameter cannot also declare a default");
        }
        validateEnumValues(parameter);
        validateDefaultSize(parameter);
    }

    private static void validateEnumValues(PipelineParameter parameter) {
        if (parameter.enumValues().isEmpty()) {
            return;
        }
        boolean distinct = new HashSet<>(parameter.enumValues()).size()
                == parameter.enumValues().size();
        boolean bounded = parameter.enumValues().stream()
                .allMatch(value -> value != null && value.length() <= MAX_ENUM_VALUE_LENGTH);
        if (!distinct || !bounded) {
            throw new PipelineGraphInvalidException("parameter enum values must be distinct and bounded");
        }
    }

    private static void validateDefaultSize(PipelineParameter parameter) {
        if (parameter.defaultValue() == null) {
            return;
        }
        int limit = parameter.type() == PipelineParameter.Type.JSON ? MAX_JSON_BYTES : MAX_TEXT_BYTES;
        int bytes = PipelineJson.writeValue(parameter.defaultValue()).getBytes(StandardCharsets.UTF_8).length;
        if (bytes > limit) {
            throw new PipelineLimitExceededException("parameter default exceeds its size limit");
        }
    }

    private static void validateConcurrency(PipelineConcurrency concurrency, Set<String> parameterNames) {
        if (concurrency == null) {
            return;
        }
        if (concurrency.maxActiveRuns() > 100) {
            throw new PipelineLimitExceededException("maxActiveRuns must be between 1 and 100");
        }
        if (concurrency.maxActiveStages() < 1 || concurrency.maxActiveStages() > 200) {
            throw new PipelineLimitExceededException("maxActiveStages must be between 1 and 200");
        }
        if (concurrency.queueTtlSeconds() < 60 || concurrency.queueTtlSeconds() > 86400) {
            throw new PipelineLimitExceededException("queueTtlSeconds must be between 60 and 86400");
        }
        validateConcurrencyKey(concurrency.key(), parameterNames);
    }

    static void validateConcurrencyKey(String key, Set<String> parameterNames) {
        if (key == null || key.isBlank() || key.length() > 128) {
            throw new PipelineGraphInvalidException("concurrency.key must be 1 to 128 characters");
        }
        Matcher matcher = PARAMETER_REFERENCE.matcher(key);
        while (matcher.find()) {
            if (!parameterNames.contains(matcher.group(1))) {
                throw new PipelineConditionInvalidException("concurrency.key references an unknown parameter");
            }
        }
        if (key.contains("${") && matcher.replaceAll("").contains("${")) {
            throw new PipelineConditionInvalidException("concurrency.key contains an unsupported interpolation");
        }
    }
}
