package com.lightningpom.core.pipeline;

import java.nio.charset.StandardCharsets;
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
        Map<String, PipelineParameter> declarations = new LinkedHashMap<>();
        for (PipelineParameter parameter : options.parameters()) {
            declarations.put(parameter.name(), parameter);
        }
        for (String name : input.keySet()) {
            if (!declarations.containsKey(name)) {
                throw new PipelineConditionInvalidException("unknown pipeline parameter " + name);
            }
        }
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
        String key = options.concurrency() == null || options.concurrency().key() == null
                ? "definition:" + definitionId
                : interpolate(options.concurrency().key(), values);
        if (key.isBlank() || key.length() > 128) {
            throw new PipelineConditionInvalidException("resolved concurrency key is invalid");
        }
        String json = PipelineJson.writeValue(values);
        if (json.getBytes(StandardCharsets.UTF_8).length > 1024 * 1024) {
            throw new PipelineLimitExceededException("pipeline parameters exceed 1 MiB");
        }
        return new Resolved(Map.copyOf(values), json, key);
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
        } catch (IllegalArgumentException invalid) {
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
