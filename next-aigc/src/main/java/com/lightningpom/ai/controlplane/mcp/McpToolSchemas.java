package com.lightningpom.ai.controlplane.mcp;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** JSON-schema fragments advertised by the write-tool registry. */
final class McpToolSchemas {

    private McpToolSchemas() {}

    static Map<String, Object> schema(Map<String, Object> properties, List<String> required) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("type", "object");
        out.put("properties", properties);
        out.put("required", required);
        out.put("additionalProperties", false);
        return out;
    }

    static Map<String, Object> string(String description) {
        return Map.of("type", "string", "description", description);
    }

    static Map<String, Object> integer(String description) {
        return Map.of("type", "integer", "description", description);
    }

    static Map<String, Object> bool(String description) {
        return Map.of("type", "boolean", "description", description);
    }

    static Map<String, Object> array(String description) {
        return Map.of("type", "array", "items", Map.of("type", "string"), "description", description);
    }

    static Map<String, Object> commandProperties() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("agentId", string("agent UUID"));
        out.put("argv", array("argv, never a shell string"));
        out.put("rootId", string("optional registered root id"));
        out.put("relativePath", string("optional path under the root"));
        out.put(
                "environment",
                Map.of("type", "object", "description", "environment overlay; dropped without the grant"));
        out.put("timeoutMillis", integer("command budget"));
        out.put("confirm", bool("must be true to execute"));
        return out;
    }
}
