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

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;
import java.util.Map;

/** The small JSON-RPC 2.0 surface Streamable HTTP clients expect from an MCP server. */
public final class McpProtocol {

    private McpProtocol() {}

    public record Request(String jsonrpc, Object id, String method, Map<String, Object> params) {}

    public record Error(int code, String message) {}

    /**
     * A JSON-RPC 2.0 response carries exactly one of {@code result} or {@code error}; the absent half is
     * omitted rather than written as {@code null}.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Response(String jsonrpc, Object id, Object result, Error error) {
        public static Response ok(Object id, Object result) {
            return new Response("2.0", id, result, null);
        }

        public static Response failed(Object id, int code, String message) {
            return new Response("2.0", id, null, new Error(code, message));
        }
    }

    public record Tool(String name, String description, Map<String, Object> inputSchema) {}

    /** MCP text content: a JSON document rendered as text so every client can display it unchanged. */
    public record Content(String type, String text) {
        public static Content json(String text) {
            return new Content("text", text);
        }
    }

    public record CallResult(List<Content> content, boolean isError) {
        public static CallResult ok(String text) {
            return new CallResult(List.of(Content.json(text)), false);
        }

        public static CallResult failed(String message) {
            return new CallResult(List.of(Content.json("{\"error\":\"" + escape(message) + "\"}")), true);
        }

        private static String escape(String value) {
            return value == null ? "" : value.replace("\\", "\\\\").replace("\"", "\\\"");
        }
    }
}
