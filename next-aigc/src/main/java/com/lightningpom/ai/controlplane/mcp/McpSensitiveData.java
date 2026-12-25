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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/** Recursive display masking for JSON-shaped tool arguments. Never logs or returns raw credential keys. */
public final class McpSensitiveData {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Pattern SENSITIVE_KEY = Pattern.compile(
            "(?i)(password|passwd|secret|token|apikey|api_key|authorization|cookie|credential|privatekey)");

    private McpSensitiveData() {}

    public static String maskJson(String rawJson, int maxChars) {
        if (rawJson == null || rawJson.isBlank()) {
            return "{}";
        }
        try {
            Object value = JSON.readValue(rawJson, Object.class);
            String masked = JSON.writeValueAsString(mask(value));
            return abbreviate(masked, maxChars);
        } catch (JacksonException failure) {
            return "{\"masked\":true,\"reason\":\"invalid-json\"}";
        }
    }

    public static String maskExcerpt(String text, int maxChars) {
        if (text == null) {
            return null;
        }
        // Output bodies are arbitrary remote text, not necessarily JSON. Mask the common bearer/token forms
        // without pretending this understands every possible encoding of a secret.
        String masked = text.replaceAll("(?i)(bearer\\s+)[A-Za-z0-9._~+/=-]+", "$1***")
                .replaceAll("(?i)((?:token|api[_-]?key|secret|password)\\s*[:=]\\s*)[^\\s,}\"]+", "$1***");
        return abbreviate(masked, maxChars);
    }

    private static Object mask(Object value) {
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> out = new LinkedHashMap<>();
            map.forEach((key, child) -> {
                String name = String.valueOf(key);
                out.put(name, SENSITIVE_KEY.matcher(name).find() ? "***" : mask(child));
            });
            return out;
        }
        if (value instanceof List<?> list) {
            List<Object> out = new ArrayList<>(list.size());
            list.forEach(child -> out.add(mask(child)));
            return out;
        }
        return value;
    }

    private static String abbreviate(String value, int maxChars) {
        int limit = Math.max(64, maxChars);
        if (value.length() <= limit) {
            return value;
        }
        return value.substring(0, limit) + "...[truncated]";
    }

    public static boolean looksSensitiveKey(String name) {
        return name != null
                && SENSITIVE_KEY.matcher(name.toLowerCase(Locale.ROOT)).find();
    }
}
