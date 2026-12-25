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

import com.lightningpom.ai.controlplane.mcp.client.McpHttpTransport.Exchange;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import tools.jackson.databind.JsonNode;

/** SSE/stdout reading, response validation and tool parsing for {@link RemoteMcpClient}. */
final class McpResponseHandling {

    private final RemoteMcpEndpoint endpoint;
    private final McpClientProperties properties;

    McpResponseHandling(RemoteMcpEndpoint endpoint, McpClientProperties properties) {
        this.endpoint = endpoint;
        this.properties = properties;
    }

    Duration timeoutForRequest() {
        return properties.capRequestTimeout(endpoint.requestTimeout());
    }

    RemoteMcpTool parseTool(JsonNode node) {
        if (!node.isObject()) {
            throw new McpTransportException(McpTransportException.Category.PROTOCOL);
        }
        String name = node.path("name").asString("");
        if (name.isEmpty() || name.length() > 200 || !name.matches("[A-Za-z0-9_.:-]+")) {
            throw new McpTransportException(McpTransportException.Category.PROTOCOL);
        }
        JsonNode schema = node.get("inputSchema");
        if (schema == null || !schema.isObject()) {
            throw new McpTransportException(McpTransportException.Category.PROTOCOL);
        }
        if (McpClientJson.writeBytes(node).length > properties.maxToolDefinitionBytes()) {
            throw new McpTransportException(McpTransportException.Category.TOOL_BUDGET_EXCEEDED);
        }
        Map<String, Object> definition = McpClientJson.map(node);
        Map<String, Object> input = McpClientJson.map(schema);
        JsonNode annotations = node.get("annotations");
        Map<String, Object> annotationMap =
                annotations != null && annotations.isObject() ? McpClientJson.map(annotations) : Map.of();
        return new RemoteMcpTool(name, node.path("description").asString(""), input, annotationMap, definition);
    }

    boolean isTooLarge(Throwable failure) {
        for (Throwable current = failure; current != null; current = current.getCause()) {
            if (current instanceof ResponseTooLargeException) {
                return true;
            }
        }
        return false;
    }

    JsonNode readSse(Exchange exchange, long expectedId) throws IOException {
        int events = 0;
        int lines = 0;
        try (BufferedReader reader =
                new BufferedReader(new InputStreamReader(exchange.openBoundedStream(), StandardCharsets.UTF_8))) {
            StringBuilder data = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) {
                if (++lines > properties.maxSseLines()) {
                    throw new McpTransportException(McpTransportException.Category.PROTOCOL);
                }
                if (line.length() > properties.maxSseLineBytes()) {
                    throw new McpTransportException(McpTransportException.Category.RESPONSE_TOO_LARGE);
                }
                if (line.isEmpty()) {
                    if (!data.isEmpty()) {
                        if (++events > properties.maxSseEvents()) {
                            throw new McpTransportException(McpTransportException.Category.PROTOCOL);
                        }
                        JsonNode response = McpClientJson.read(data.toString());
                        data.setLength(0);
                        if (isMatchingResponse(response, expectedId)) {
                            return validateResponse(response, expectedId);
                        }
                    }
                    continue;
                }
                if (line.startsWith(":")) {
                    continue;
                }
                if (line.startsWith("data:")) {
                    String value = line.substring(5);
                    if (value.startsWith(" ")) {
                        value = value.substring(1);
                    }
                    if (!data.isEmpty()) {
                        data.append('\n');
                    }
                    data.append(value);
                }
                // event:, id:, retry: and unknown fields do not carry the JSON payload we need.
            }
            if (!data.isEmpty() && ++events <= properties.maxSseEvents()) {
                JsonNode response = McpClientJson.read(data.toString());
                if (isMatchingResponse(response, expectedId)) {
                    return validateResponse(response, expectedId);
                }
            }
        } catch (ResponseTooLargeException failure) {
            throw new McpTransportException(McpTransportException.Category.RESPONSE_TOO_LARGE);
        }
        throw new McpTransportException(McpTransportException.Category.PROTOCOL);
    }

    boolean isMatchingResponse(JsonNode response, long expectedId) {
        return response != null
                && response.isObject()
                && response.has("id")
                && response.get("id").isNumber()
                && response.get("id").asLong() == expectedId;
    }

    JsonNode validateResponse(JsonNode response, long expectedId) {
        if (response == null
                || !response.isObject()
                || !"2.0".equals(response.path("jsonrpc").asString(null))
                || !response.has("id")
                || !response.get("id").isNumber()
                || response.get("id").asLong() != expectedId
                || response.has("result") == response.has("error")) {
            throw new McpTransportException(McpTransportException.Category.PROTOCOL);
        }
        if (response.has("error")) {
            JsonNode error = response.get("error");
            if (error == null || !error.isObject() || !error.path("code").isNumber()) {
                throw new McpTransportException(McpTransportException.Category.PROTOCOL);
            }
            throw McpTransportException.rpc(error.path("code").asInt());
        }
        return response.get("result");
    }
}
