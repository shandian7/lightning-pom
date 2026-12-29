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

import com.lightningpom.core.pipeline.PipelineDefinitionOptions;
import com.lightningpom.core.pipeline.PipelineLimitExceededException;
import com.lightningpom.core.pipeline.PipelineParameter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Validates trigger parameters and freezes the v2 concurrency key. */
public final class PipelineParameterResolver {

    private static final Pattern PARAMETER_REFERENCE = Pattern.compile("\\$\\{params\\.([A-Za-z_][A-Za-z0-9_]*)\\}");

    private PipelineParameterResolver() {}

    public static Resolved resolve(PipelineDefinitionOptions options, UUID definitionId, Map<String, Object> provided) {
        Map<String, Object> input = provided == null ? Map.of() : provided;
        Map<String, PipelineParameter> declarations = declarations(options);
        validateProvided(declarations, input);
        Map<String, Object> values = resolvedValues(options, input);
        String key = concurrencyKey(options, definitionId, values);
        String json = PipelineJson.writeValue(values);
        if (json.getBytes(StandardCharsets.UTF_8).length > 1024 * 1024) {
            throw new PipelineLimitExceededException("pipeline parameters exceed 1 MiB");
        }
        return new Resolved(Map.copyOf(values), json, key);
    }

    private static Map<String, Object> resolvedValues(PipelineDefinitionOptions options, Map<String, Object> input) {
        Map<String, Object> values = new LinkedHashMap<>();
        for (PipelineParameter parameter : options.parameters()) {
            Object value = input.containsKey(parameter.name()) ? input.get(parameter.name()) : parameter.defaultValue();
            if (value == null) {
                if (parameter.required()) {
                    throw new PipelineConditionInvalidException("pipeline parameter is required: " + parameter.name());
                }
                continue;
            }
            validate(parameter, value);
            values.put(
                    parameter.name(),
                    parameter.type() == PipelineParameter.Type.SECRET ? parameterSecretReference(value) : value);
        }
        return values;
    }

    private static String concurrencyKey(
            PipelineDefinitionOptions options, UUID definitionId, Map<String, Object> values) {
        String key = options.concurrency() == null || options.concurrency().key() == null
                ? "definition:" + definitionId
                : interpolate(options.concurrency().key(), values);
        if (key.isBlank() || key.length() > 128) {
            throw new PipelineConditionInvalidException("resolved concurrency key is invalid");
        }
        return key;
    }

    /** Template instantiation turns supplied values into defaults on the receiving tenant's copy. */
    public static PipelineDefinitionOptions withDefaults(
            PipelineDefinitionOptions options, Map<String, Object> provided) {
        Map<String, Object> input = provided == null ? Map.of() : provided;
        Map<String, PipelineParameter> declarations = declarations(options);
        validateProvided(declarations, input);
        if (input.isEmpty()) {
            return options;
        }
        List<PipelineParameter> parameters = new ArrayList<>();
        for (PipelineParameter parameter : options.parameters()) {
            if (!input.containsKey(parameter.name())) {
                parameters.add(parameter);
                continue;
            }
            Object value = input.get(parameter.name());
            if (parameter.type() == PipelineParameter.Type.SECRET) {
                value = parameterSecretReference(value);
            }
            parameters.add(new PipelineParameter(
                    parameter.name(),
                    parameter.type(),
                    parameter.required(),
                    value,
                    parameter.enumValues(),
                    parameter.description(),
                    parameter.secret()));
        }
        return new PipelineDefinitionOptions(
                options.formatVersion(),
                options.maxParallelStages(),
                options.maxParallelInstances(),
                options.defaultFailurePolicy(),
                options.runTimeoutSeconds(),
                List.copyOf(parameters),
                options.concurrency());
    }

    private static Map<String, PipelineParameter> declarations(PipelineDefinitionOptions options) {
        Map<String, PipelineParameter> declarations = new LinkedHashMap<>();
        for (PipelineParameter parameter : options.parameters()) {
            declarations.put(parameter.name(), parameter);
        }
        return declarations;
    }

    private static void validateProvided(Map<String, PipelineParameter> declarations, Map<String, Object> provided) {
        for (Map.Entry<String, Object> entry : provided.entrySet()) {
            String name = entry.getKey();
            PipelineParameter parameter = declarations.get(name);
            if (parameter == null) {
                throw new PipelineConditionInvalidException("unknown pipeline parameter " + name);
            }
            Object value = entry.getValue();
            if (value == null) {
                if (parameter.required()) {
                    throw new PipelineConditionInvalidException("pipeline parameter is required: " + name);
                }
                continue;
            }
            validate(parameter, value);
            if (parameter.type() == PipelineParameter.Type.SECRET) {
                parameterSecretReference(value);
            }
        }
    }

    private static void validate(PipelineParameter parameter, Object value) {
        int limit = parameter.type() == PipelineParameter.Type.JSON ? 256 * 1024 : 64 * 1024;
        if (PipelineJson.writeValue(value).getBytes(StandardCharsets.UTF_8).length > limit) {
            throw new PipelineLimitExceededException("pipeline parameter exceeds its size limit: " + parameter.name());
        }
        boolean valid = switch (parameter.type()) {
            case STRING, SECRET -> value instanceof String;
            case NUMBER -> value instanceof Number;
            case BOOLEAN -> value instanceof Boolean;
            case JSON -> value instanceof Map<?, ?> || value instanceof List<?>;
        };
        if (!valid) {
            throw new PipelineConditionInvalidException("pipeline parameter type is invalid: " + parameter.name());
        }
        if (!parameter.enumValues().isEmpty() && !parameter.enumValues().contains(String.valueOf(value))) {
            throw new PipelineConditionInvalidException("pipeline parameter is outside its enum: " + parameter.name());
        }
    }

    private static String parameterSecretReference(Object value) {
        try {
            return UUID.fromString((String) value).toString();
        } catch (IllegalArgumentException _) {
            throw new PipelineConditionInvalidException("SECRET parameter must be a secret reference UUID");
        }
    }

    private static String interpolate(String template, Map<String, Object> values) {
        Matcher matcher = PARAMETER_REFERENCE.matcher(template);
        StringBuilder out = new StringBuilder();
        while (matcher.find()) {
            String name = matcher.group(1);
            if (!values.containsKey(name)) {
                throw new PipelineConditionInvalidException("concurrency key parameter is missing: " + name);
            }
            String replacement = PipelineJson.writeValue(values.get(name));
            if (replacement.startsWith("\"") && replacement.endsWith("\"")) {
                replacement = replacement.substring(1, replacement.length() - 1);
            }
            matcher.appendReplacement(out, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(out);
        if (out.toString().contains("${")) {
            throw new PipelineConditionInvalidException("concurrency key contains an unsupported interpolation");
        }
        return out.toString();
    }

    public record Resolved(Map<String, Object> values, String json, String concurrencyKey) {
        public Resolved {
            values = Map.copyOf(values);
        }
    }
}
