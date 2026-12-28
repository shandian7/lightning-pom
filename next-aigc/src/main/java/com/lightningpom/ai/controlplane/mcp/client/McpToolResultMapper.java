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
package com.lightningpom.ai.controlplane.mcp.client;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;

/** Normalizes untrusted MCP tool output and masks only arguments/display excerpts. */
public final class McpToolResultMapper {

    private static final String MASK = "***";
    private static final Pattern AUTHORIZATION = Pattern.compile("(?i)\\b(bearer|basic)\\s+[A-Za-z0-9._~+/=-]+");
    private static final Pattern SECRET_ASSIGNMENT =
            Pattern.compile("(?i)((?:password|passwd|secret|token|api[_-]?key|authorization|cookie)"
                    + "[A-Za-z0-9_.-]*\\s*[\"']?\\s*[:=]\\s*[\"']?)[^\"'\\s,;&}]+");

    private final int maxResultChars;
    private final int maxExcerptChars;

    public McpToolResultMapper(McpClientProperties properties) {
        this(properties.maxToolResultChars(), properties.maxToolOutputExcerptChars());
    }

    public McpToolResultMapper(int maxResultChars, int maxExcerptChars) {
        if (maxResultChars <= 0 || maxExcerptChars <= 0 || maxExcerptChars > maxResultChars) {
            throw new IllegalArgumentException("invalid MCP result character budgets");
        }
        this.maxResultChars = maxResultChars;
        this.maxExcerptChars = maxExcerptChars;
    }

    public McpToolResult map(JsonNode result) {
        if (result == null || !result.isObject()) {
            throw new McpTransportException(McpTransportException.Category.PROTOCOL);
        }
        StringBuilder text = new StringBuilder();
        appendContent(text, result.get("content"));
        Object structuredValue = appendStructured(text, result.get("structuredContent"));
        if (text.isEmpty()) {
            text.append("[MCP tool returned no textual content]");
        }
        String full = text.toString();
        String modelText = truncateWithMarker(full, maxResultChars);
        String excerpt = buildExcerpt(full);
        boolean error = result.path("isError").asBoolean(false);
        return new McpToolResult(modelText, excerpt, structuredValue, error, full.length() > maxResultChars, null);
    }

    private static void appendContent(StringBuilder text, JsonNode content) {
        if (content == null || content.isNull()) {
            return;
        }
        if (!content.isArray()) {
            throw new McpTransportException(McpTransportException.Category.PROTOCOL);
        }
        for (JsonNode item : content) {
            appendContentItem(text, item);
        }
    }

    private static void appendContentItem(StringBuilder text, JsonNode item) {
        if (!item.isObject()) {
            throw new McpTransportException(McpTransportException.Category.PROTOCOL);
        }
        if (!text.isEmpty()) {
            text.append('\n');
        }
        String type = item.path("type").asString("");
        if ("text".equals(type)) {
            JsonNode value = item.get("text");
            if (value == null || !value.isString()) {
                throw new McpTransportException(McpTransportException.Category.PROTOCOL);
            }
            text.append(value.asString());
        } else {
            text.append("[non-text MCP content omitted: ")
                    .append(safeContentType(type))
                    .append(']');
        }
    }

    private Object appendStructured(StringBuilder text, JsonNode structured) {
        if (structured == null || structured.isNull()) {
            return null;
        }
        Object value = McpClientJson.JSON.convertValue(structured, Object.class);
        // Some servers return only structuredContent. It is serialized as data, never executed.
        if (text.isEmpty()) {
            text.append(McpClientJson.write(value));
        }
        return value;
    }

    private String buildExcerpt(String full) {
        String excerptSource = full.length() > maxExcerptChars ? full.substring(0, maxExcerptChars) : full;
        String excerpt = maskText(excerptSource);
        return full.length() > maxExcerptChars ? excerpt + "..." : excerpt;
    }

    /** Recursively replaces sensitive object keys; used for argumentsMasked and display JSON. */
    public Object maskSecrets(Object value) {
        return maskSecrets(value, 0);
    }

    public String maskJson(Object value) {
        return McpClientJson.write(maskSecrets(value));
    }

    public String maskText(String value) {
        if (value == null) {
            return "";
        }
        String masked = AUTHORIZATION.matcher(value).replaceAll("$1 " + MASK);
        return SECRET_ASSIGNMENT.matcher(masked).replaceAll("$1" + MASK);
    }

    public String truncate(String value, int maximumChars) {
        if (value == null) {
            return "";
        }
        return truncateWithMarker(value, maximumChars);
    }

    private Object maskSecrets(Object value, int depth) {
        if (value == null || value instanceof Number || value instanceof Boolean) {
            return value;
        }
        if (value instanceof String text) {
            return maskText(text);
        }
        if (depth > 64) {
            return MASK;
        }
        if (value instanceof Map<?, ?> map) {
            return maskMap(map, depth);
        }
        if (value instanceof Iterable<?> values) {
            return maskIterable(values, depth);
        }
        if (value.getClass().isArray()) {
            return maskArray(value, depth);
        }
        return maskText(String.valueOf(value));
    }

    private Object maskMap(Map<?, ?> map, int depth) {
        LinkedHashMap<String, Object> result = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            String key = String.valueOf(entry.getKey());
            result.put(key, isSensitiveKey(key) ? MASK : maskSecrets(entry.getValue(), depth + 1));
        }
        return result;
    }

    private Object maskIterable(Iterable<?> values, int depth) {
        List<Object> result = new ArrayList<>();
        for (Object item : values) {
            result.add(maskSecrets(item, depth + 1));
        }
        return result;
    }

    private Object maskArray(Object array, int depth) {
        int length = java.lang.reflect.Array.getLength(array);
        List<Object> result = new ArrayList<>(length);
        for (int i = 0; i < length; i++) {
            result.add(maskSecrets(java.lang.reflect.Array.get(array, i), depth + 1));
        }
        return result;
    }

    private static boolean isSensitiveKey(String key) {
        String normalized = key.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
        return normalized.contains("password")
                || normalized.contains("passwd")
                || normalized.contains("secret")
                || normalized.contains("token")
                || normalized.contains("apikey")
                || normalized.contains("authorization")
                || normalized.contains("cookie")
                || normalized.contains("credential")
                || normalized.equals("key")
                || normalized.endsWith("accesskey");
    }

    private static String safeContentType(String type) {
        if (type == null || !type.matches("[A-Za-z0-9._-]{1,40}")) {
            return "unknown";
        }
        return type;
    }

    private static String truncateWithMarker(String value, int maximumChars) {
        if (value.length() <= maximumChars) {
            return value;
        }
        String marker = "\n...[LightningPom: tool output truncated at " + maximumChars + " characters]";
        int prefixLength = Math.max(0, maximumChars - marker.length());
        return value.substring(0, prefixLength) + marker;
    }
}
