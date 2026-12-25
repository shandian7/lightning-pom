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

import java.util.Map;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** JSON codec private to the transport, keeping this slice independent of McpJson's API. */
final class McpClientJson {

    static final JsonMapper JSON = JsonMapper.builder().build();
    static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {};

    private McpClientJson() {}

    static String write(Object value) {
        try {
            return JSON.writeValueAsString(value);
        } catch (JacksonException failure) {
            throw new McpTransportException(McpTransportException.Category.REQUEST_REJECTED);
        }
    }

    static byte[] writeBytes(Object value) {
        try {
            return JSON.writeValueAsBytes(value);
        } catch (JacksonException failure) {
            throw new McpTransportException(McpTransportException.Category.REQUEST_REJECTED);
        }
    }

    static JsonNode read(byte[] bytes) {
        try {
            return JSON.readTree(bytes);
        } catch (JacksonException failure) {
            throw new McpTransportException(McpTransportException.Category.PROTOCOL);
        }
    }

    static JsonNode read(String text) {
        try {
            return JSON.readTree(text);
        } catch (JacksonException failure) {
            throw new McpTransportException(McpTransportException.Category.PROTOCOL);
        }
    }

    static Map<String, Object> map(JsonNode node) {
        try {
            return JSON.convertValue(node, MAP);
        } catch (JacksonException failure) {
            throw new McpTransportException(McpTransportException.Category.PROTOCOL);
        }
    }
}
