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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

class McpToolResultMapperTest {

    @Test
    void concatenatesTextOmitsBinaryAndTruncatesWithMarker() {
        McpToolResultMapper mapper = new McpToolResultMapper(100, 40);
        JsonNode result = McpClientJson.read("""
                {"content":[
                  {"type":"text","text":"first"},
                  {"type":"image","data":"AAAA"},
                  {"type":"text","text":"second"}],
                 "isError":true}
                """);
        McpToolResult normalized = mapper.map(result);
        assertTrue(normalized.error());
        assertTrue(normalized.text().startsWith("first\n[non-text"));
        assertTrue(normalized.text().contains("second"));

        String longText = "x".repeat(500);
        JsonNode large =
                McpClientJson.JSON.valueToTree(Map.of("content", List.of(Map.of("type", "text", "text", longText))));
        McpToolResult truncated = mapper.map(large);
        assertTrue(truncated.truncated());
        assertTrue(truncated.text().length() <= 100);
        assertTrue(truncated.text().contains("truncated"));
        assertTrue(truncated.excerptMasked().length() <= 44);
    }

    @Test
    void recursivelyMasksSensitiveKeysAndCommonCredentialText() {
        McpToolResultMapper mapper = new McpToolResultMapper(32_000, 2_000);
        Map<String, Object> arguments = new LinkedHashMap<>();
        arguments.put("query", "safe");
        arguments.put("apiKey", "key-value");
        arguments.put("nested", Map.of("Authorization", "Bearer abc.def", "count", 2));
        arguments.put("items", List.of(Map.of("cookie", "session=secret", "name", "visible")));
        Map<String, Object> masked = cast(mapper.maskSecrets(arguments));
        assertEquals("safe", masked.get("query"));
        assertEquals("***", masked.get("apiKey"));
        assertEquals("***", cast(masked.get("nested")).get("Authorization"));
        assertEquals("***", cast(((List<?>) masked.get("items")).get(0)).get("cookie"));
        assertEquals(2, cast(masked.get("nested")).get("count"));
        String text = mapper.maskText("Authorization: Bearer abc.def password=hunter2");
        assertFalse(text.contains("abc.def"));
        assertFalse(text.contains("hunter2"));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> cast(Object value) {
        return (Map<String, Object>) value;
    }
}
