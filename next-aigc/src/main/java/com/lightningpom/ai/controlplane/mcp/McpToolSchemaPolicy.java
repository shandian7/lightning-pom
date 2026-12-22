package com.lightningpom.ai.controlplane.mcp;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The conservative JSON Schema subset accepted for function calling. This is a model-compatibility gate, not
 * a substitute for the remote server's own argument validation.
 */
public final class McpToolSchemaPolicy {

    private static final Set<String> TYPES =
            Set.of("object", "array", "string", "number", "integer", "boolean", "null");
    private static final Set<String> FORBIDDEN = Set.of(
            "$ref",
            "$defs",
            "definitions",
            "oneOf",
            "anyOf",
            "allOf",
            "not",
            "if",
            "then",
            "else",
            "patternProperties");

    public Map<String, Object> requireSupported(Map<String, Object> schema) {
        List<String> problems = new ArrayList<>();
        inspect(schema, "$", problems, true);
        if (!problems.isEmpty()) {
            throw new IllegalArgumentException("unsupported tool input schema: " + String.join(", ", problems));
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> projected = (Map<String, Object>) project(schema);
        return java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(projected));
    }

    private void inspect(Map<?, ?> schema, String path, List<String> problems, boolean root) {
        if (schema == null) {
            problems.add(path + " is missing");
            return;
        }
        for (String forbidden : FORBIDDEN) {
            if (schema.containsKey(forbidden)) {
                problems.add(path + " uses " + forbidden);
            }
        }
        Object rawType = schema.get("type");
        if (rawType == null) {
            problems.add(path + " has no type");
        } else if (rawType instanceof String type) {
            if (!TYPES.contains(type)) {
                problems.add(path + " has unsupported type " + type);
            }
            if (root && !"object".equals(type)) {
                problems.add("root type must be object");
            }
        } else if (rawType instanceof List<?> types) {
            if (types.isEmpty()
                    || types.stream().anyMatch(type -> !(type instanceof String text) || !TYPES.contains(text))) {
                problems.add(path + " has an invalid type array");
            }
            if (root) {
                problems.add("root type must be object");
            }
        } else {
            problems.add(path + " has an invalid type");
        }

        if (schema.containsKey("properties")) {
            if (!(schema.get("properties") instanceof Map<?, ?> properties)) {
                problems.add(path + ".properties must be an object");
            } else {
                for (Map.Entry<?, ?> entry : properties.entrySet()) {
                    if (!(entry.getKey() instanceof String name) || name.isBlank()) {
                        problems.add(path + ".properties contains an invalid name");
                    } else if (entry.getValue() instanceof Map<?, ?> child) {
                        inspect(child, path + ".properties." + name, problems, false);
                    } else {
                        problems.add(path + ".properties." + name + " must be a schema");
                    }
                }
            }
        } else if (root) {
            problems.add("root properties is missing");
        }
        if (schema.containsKey("enum") && (!(schema.get("enum") instanceof List<?> values) || values.isEmpty())) {
            problems.add(path + ".enum must be a non-empty array");
        }
        if (schema.containsKey("required")) {
            if (!(schema.get("required") instanceof List<?> required)
                    || required.stream().anyMatch(name -> !(name instanceof String))) {
                problems.add(path + ".required must be a string array");
            }
        }
        if (schema.containsKey("additionalProperties") && !(schema.get("additionalProperties") instanceof Boolean)) {
            problems.add(path + ".additionalProperties must be boolean in P0");
        }
        if (schema.containsKey("items")) {
            if (schema.get("items") instanceof Map<?, ?> items) {
                inspect(items, path + ".items", problems, false);
            } else {
                problems.add(path + ".items must be one schema");
            }
        }
    }

    private Object project(Map<?, ?> schema) {
        java.util.LinkedHashMap<String, Object> out = new java.util.LinkedHashMap<>();
        copyIfPresent(schema, out, "type", "description", "enum", "required", "additionalProperties");
        if (schema.get("properties") instanceof Map<?, ?> properties) {
            java.util.LinkedHashMap<String, Object> projectedProperties = new java.util.LinkedHashMap<>();
            properties.forEach((name, child) -> {
                if (name instanceof String key && child instanceof Map<?, ?> childSchema) {
                    projectedProperties.put(key, project(childSchema));
                }
            });
            out.put("properties", projectedProperties);
        }
        if (schema.get("items") instanceof Map<?, ?> items) {
            out.put("items", project(items));
        }
        return out;
    }

    private static void copyIfPresent(Map<?, ?> source, Map<String, Object> target, String... keys) {
        for (String key : keys) {
            if (source.containsKey(key)) {
                Object value = source.get(key);
                if ("required".equals(key) && value instanceof List<?> list) {
                    value = List.copyOf(list);
                }
                target.put(key, value);
            }
        }
    }
}
