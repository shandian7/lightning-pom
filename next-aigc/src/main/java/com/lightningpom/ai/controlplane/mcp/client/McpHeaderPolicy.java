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

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Validates user-supplied MCP headers without ever retaining or rendering their values in errors. */
public final class McpHeaderPolicy {

    private static final Pattern TOKEN = Pattern.compile("[!#$%&'*+.^_`|~0-9A-Za-z-]+");
    private static final Set<String> FORBIDDEN = Set.of(
            "host",
            "content-length",
            "transfer-encoding",
            "connection",
            "cookie",
            "cookie2",
            "upgrade",
            "proxy-connection",
            "keep-alive",
            "te",
            "trailer",
            "expect",
            "via",
            "accept",
            "content-type",
            "mcp-session-id",
            "mcp-protocol-version");

    private McpHeaderPolicy() {}

    public static Map<String, String> validate(Map<String, String> headers, int maxHeaders, int maxJsonBytes) {
        if (headers == null || headers.isEmpty()) {
            return Map.of();
        }
        if (headers.size() > maxHeaders) {
            throw new McpTransportException(McpTransportException.Category.REQUEST_REJECTED);
        }
        // The JSON budget is checked on the actual UTF-8 bytes of names and values; callers that
        // still have the original JSON should additionally check its exact serialized byte length.
        LinkedHashMap<String, String> checked = new LinkedHashMap<>();
        int bytes = 2;
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            bytes = checkEntry(entry, checked, bytes, maxJsonBytes);
        }
        return Map.copyOf(checked);
    }

    /** Adds one header, or refuses it: unknown shape, forbidden name, bad value, over budget or a duplicate. */
    private static int checkEntry(
            Map.Entry<String, String> entry, LinkedHashMap<String, String> checked, int bytes, int maxJsonBytes) {
        String name = entry.getKey();
        String value = entry.getValue();
        if (name == null
                || !TOKEN.matcher(name).matches()
                || value == null
                || FORBIDDEN.contains(name.toLowerCase(Locale.ROOT))) {
            throw new McpTransportException(McpTransportException.Category.REQUEST_REJECTED);
        }
        if (!validValue(value)) {
            throw new McpTransportException(McpTransportException.Category.REQUEST_REJECTED);
        }
        bytes += name.getBytes(StandardCharsets.UTF_8).length + value.getBytes(StandardCharsets.UTF_8).length + 8;
        if (bytes > maxJsonBytes) {
            throw new McpTransportException(McpTransportException.Category.REQUEST_REJECTED);
        }
        if (checked.putIfAbsent(name, value) != null) {
            throw new McpTransportException(McpTransportException.Category.REQUEST_REJECTED);
        }
        return bytes;
    }

    public static Map<String, String> validate(Map<String, String> headers) {
        return validate(headers, 20, 16_384);
    }

    public static boolean isForbidden(String name) {
        return name == null || FORBIDDEN.contains(name.toLowerCase(Locale.ROOT));
    }

    public static List<String> forbiddenNames() {
        return List.copyOf(FORBIDDEN);
    }

    private static boolean validValue(String value) {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '\r' || c == '\n' || c == 0x7f || (c < 0x20 && c != '\t')) {
                return false;
            }
        }
        return true;
    }
}
