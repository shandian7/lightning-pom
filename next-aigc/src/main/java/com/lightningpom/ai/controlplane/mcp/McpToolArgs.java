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

import com.lightningpom.core.TenantId;
import com.lightningpom.core.security.Principal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Typed argument view and confirmation preview for one write-tool invocation. */
record McpToolArgs(Principal caller, String clientId, Map<String, Object> values, Instant now) {

    /** How much of a written file the preview shows; the count carries the size, this carries the shape. */
    private static final int CONTENT_PREVIEW_CHARS = 200;

    TenantId tenant() {
        return caller.tenant();
    }

    String string(String key) {
        Object value = values.get(key);
        if (!(value instanceof String text) || text.isBlank()) {
            throw new IllegalArgumentException(key + " is required");
        }
        return text;
    }

    String optional(String key) {
        Object value = values.get(key);
        return value instanceof String text && !text.isBlank() ? text : null;
    }

    UUID uuid(String key) {
        return UUID.fromString(string(key));
    }

    boolean bool(String key, boolean fallback) {
        Object value = values.get(key);
        return value instanceof Boolean flag ? flag : fallback;
    }

    int number(String key, int fallback) {
        Object value = values.get(key);
        if (value == null) {
            return fallback;
        }
        if (!(value instanceof Number number)) {
            throw new IllegalArgumentException(key + " must be a number");
        }
        return number.intValue();
    }

    /** A wait budget clamped to the range the agent can honour, rather than passed through as given. */
    int boundedNumber(String key, int fallback, int min, int max) {
        return Math.max(min, Math.min(number(key, fallback), max));
    }

    List<String> strings(String key) {
        Object value = values.get(key);
        if (!(value instanceof List<?> list) || list.isEmpty()) {
            throw new IllegalArgumentException(key + " must be a non-empty array of strings");
        }
        List<String> out = new ArrayList<>();
        for (Object item : list) {
            if (!(item instanceof String text)) {
                throw new IllegalArgumentException(key + " must contain only strings");
            }
            out.add(text);
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    Map<String, String> stringMap(String key) {
        Object value = values.get(key);
        if (!(value instanceof Map<?, ?> map)) {
            return Map.of();
        }
        Map<String, String> out = new LinkedHashMap<>();
        map.forEach((k, v) -> {
            if (k instanceof String name && v instanceof String text) {
                out.put(name, text);
            }
        });
        return out;
    }

    /**
     * What the human confirming the call is shown. The command and the shape of the write are the facts a
     * confirmation is about: {@code argv} is the command that will run, and {@code content} is how much
     * will be written and how it begins - truncated, because the point is recognisability, not a second
     * copy of the payload. Values of {@code environment} stay masked: a name there can be recognised from
     * the other fields, while a value is exactly what the platform's secret rule exists to keep out of a
     * reader's hands.
     */
    Map<String, Object> preview() {
        Map<String, Object> out = new LinkedHashMap<>();
        values.forEach((key, value) -> {
            if (key.equals("environment") || key.equals("confirmationToken")) {
                out.put(key, "***");
            } else if (key.equals("content") && value instanceof String text) {
                out.put("contentChars", text.length());
                out.put(
                        "contentPreview",
                        text.length() <= CONTENT_PREVIEW_CHARS ? text : text.substring(0, CONTENT_PREVIEW_CHARS) + "…");
            } else if (value instanceof List<?> list) {
                out.put(key, key.equals("argv") ? list : list.size() + " item(s)");
            } else {
                out.put(key, value);
            }
        });
        return out;
    }
}
