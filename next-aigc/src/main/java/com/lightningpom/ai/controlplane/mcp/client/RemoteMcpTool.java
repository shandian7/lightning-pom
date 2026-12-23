package com.lightningpom.ai.controlplane.mcp.client;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** A validated tools/list entry plus its complete original JSON object for later WP1 sync. */
public record RemoteMcpTool(
        String name,
        String description,
        Map<String, Object> inputSchema,
        Map<String, Object> annotations,
        Map<String, Object> definition) {

    public RemoteMcpTool {
        // Jackson JSON objects may contain explicit null values; Map.copyOf would reject them.
        definition = immutableNullableMap(definition);
        inputSchema = inputSchema == null ? Map.of() : immutableNullableMap(inputSchema);
        annotations = annotations == null ? Map.of() : immutableNullableMap(annotations);
        description = description == null ? "" : description;
    }

    private static Map<String, Object> immutableNullableMap(Map<String, Object> source) {
        return Collections.unmodifiableMap(new LinkedHashMap<>(source));
    }
}
