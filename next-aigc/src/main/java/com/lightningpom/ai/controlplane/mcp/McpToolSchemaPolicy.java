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
        inspectType(schema, path, problems, root);
        inspectProperties(schema, path, problems, root);
        inspectConstraints(schema, path, problems);
        if (schema.containsKey("items")) {
            if (schema.get("items") instanceof Map<?, ?> items) {
                inspect(items, path + ".items", problems, false);
            } else {
                problems.add(path + ".items must be one schema");
            }
        }
    }

    private static void inspectType(Map<?, ?> schema, String path, List<String> problems, boolean root) {
        Object rawType = schema.get("type");
        if (rawType == null) {
            problems.add(path + " has no type");
        } else if (rawType instanceof String type) {
            inspectStringType(type, path, problems, root);
        } else if (rawType instanceof List<?> types) {
            inspectTypeArray(types, path, problems, root);
        } else {
            problems.add(path + " has an invalid type");
        }
    }

    private static void inspectStringType(String type, String path, List<String> problems, boolean root) {
        if (!TYPES.contains(type)) {
            problems.add(path + " has unsupported type " + type);
        }
        if (root && !"object".equals(type)) {
            problems.add("root type must be object");
        }
    }

    private static void inspectTypeArray(List<?> types, String path, List<String> problems, boolean root) {
        if (types.isEmpty()
                || types.stream().anyMatch(type -> !(type instanceof String text) || !TYPES.contains(text))) {
            problems.add(path + " has an invalid type array");
        }
        if (root) {
            problems.add("root type must be object");
        }
    }

    private void inspectProperties(Map<?, ?> schema, String path, List<String> problems, boolean root) {
        if (!schema.containsKey("properties")) {
            if (root) {
                problems.add("root properties is missing");
            }
            return;
        }
        if (!(schema.get("properties") instanceof Map<?, ?> properties)) {
            problems.add(path + ".properties must be an object");
            return;
        }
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

    private static void inspectConstraints(Map<?, ?> schema, String path, List<String> problems) {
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
