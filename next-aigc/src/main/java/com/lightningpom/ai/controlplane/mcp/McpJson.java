package com.lightningpom.ai.controlplane.mcp;

import tools.jackson.databind.json.JsonMapper;

/** The one JSON codec for the MCP surface, separate from the control plane's HTTP binder. */
public final class McpJson {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private McpJson() {}

    public static String write(Object value) {
        return JSON.writeValueAsString(value);
    }

    public static <T> T read(String body, Class<T> type) {
        return JSON.readValue(body, type);
    }
}
