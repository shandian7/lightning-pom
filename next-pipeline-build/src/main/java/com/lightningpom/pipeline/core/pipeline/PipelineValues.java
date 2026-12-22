package com.lightningpom.pipeline.core.pipeline;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Deep-copies JSON-shaped values held by immutable orchestration records. */
final class PipelineValues {

    private PipelineValues() {}

    static Object immutable(Object value) {
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> copy = new LinkedHashMap<>();
            map.forEach((key, item) -> copy.put(String.valueOf(key), immutable(item)));
            return Collections.unmodifiableMap(copy);
        }
        if (value instanceof List<?> list) {
            return list.stream().map(PipelineValues::immutable).toList();
        }
        return value;
    }

    static Map<String, Object> immutableMap(Map<String, Object> value) {
        if (value == null) {
            return Map.of();
        }
        Map<String, Object> copy = new LinkedHashMap<>();
        value.forEach((key, item) -> copy.put(key, immutable(item)));
        return Collections.unmodifiableMap(copy);
    }

    static List<Map<String, Object>> immutableMaps(List<Map<String, Object>> value) {
        if (value == null) {
            return List.of();
        }
        return value.stream().map(PipelineValues::immutableMap).toList();
    }
}
