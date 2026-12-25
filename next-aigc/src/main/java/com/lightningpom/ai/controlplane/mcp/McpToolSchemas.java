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
