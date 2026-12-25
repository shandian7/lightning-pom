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

import java.util.Objects;

/**
 * A safe, stable transport failure. The message contains only a fixed category description and
 * optional numeric HTTP/JSON-RPC status; it deliberately has no cause attachment because low-level
 * IO exceptions can contain a request URI. Endpoint paths must never be copied to model output,
 * browser SSE or logs from this exception.
 */
public final class McpTransportException extends RuntimeException {

    public enum Category {
        DISABLED("MCP_CLIENT_DISABLED", "remote MCP is disabled"),
        URL_BLOCKED("MCP_URL_BLOCKED", "the MCP endpoint is not allowed"),
        AUTH("MCP_AUTH_FAILED", "the MCP endpoint rejected authentication"),
        TIMEOUT("MCP_TIMEOUT", "the MCP endpoint timed out"),
        PROTOCOL("MCP_PROTOCOL_ERROR", "the MCP endpoint returned an invalid response"),
        PROTOCOL_UNSUPPORTED("MCP_PROTOCOL_UNSUPPORTED", "the MCP protocol version is not supported"),
        REDIRECT_BLOCKED("MCP_REDIRECT_BLOCKED", "MCP redirects are not allowed"),
        RESPONSE_TOO_LARGE("MCP_RESPONSE_TOO_LARGE", "the MCP response exceeds the configured limit"),
        TOOL_BUDGET_EXCEEDED("MCP_TOOL_BUDGET_EXCEEDED", "the MCP tool catalogue exceeds the configured limit"),
        UNAVAILABLE("MCP_UNAVAILABLE", "the MCP endpoint is unavailable"),
        SESSION_EXPIRED("MCP_SESSION_EXPIRED", "the MCP session no longer exists"),
        REQUEST_REJECTED("MCP_REQUEST_REJECTED", "the MCP request was rejected"),
        CANCELLED("MCP_CANCELLED", "the MCP call was cancelled"),
        INTERRUPTED("MCP_INTERRUPTED", "the MCP call was interrupted"),
        RPC_ERROR("MCP_RPC_ERROR", "the MCP server returned a JSON-RPC error");

        private final String code;
        private final String safeDescription;

        Category(String code, String safeDescription) {
            this.code = code;
            this.safeDescription = safeDescription;
        }

        public String code() {
            return code;
        }
    }

    private final Category category;
    private final int httpStatus;
    private final int rpcCode;

    public McpTransportException(Category category) {
        this(category, 0, 0);
    }

    public McpTransportException(Category category, int httpStatus) {
        this(category, httpStatus, 0);
    }

    private McpTransportException(Category category, int httpStatus, int rpcCode) {
        super(Objects.requireNonNull(category).code() + ": " + category.safeDescription
                + (httpStatus > 0 ? " (HTTP " + httpStatus + ")" : "")
                + (rpcCode != 0 ? " (JSON-RPC " + rpcCode + ")" : ""));
        this.category = category;
        this.httpStatus = Math.max(0, httpStatus);
        this.rpcCode = rpcCode;
    }

    public static McpTransportException rpc(int remoteCode) {
        return new McpTransportException(Category.RPC_ERROR, 0, remoteCode);
    }

    /** Stable enum-name category (for example {@code URL_BLOCKED}); also used by HTTP mapping. */
    public String category() {
        return category.name();
    }

    public Category categoryKind() {
        return category;
    }

    public String code() {
        return category.code();
    }

    public int httpStatus() {
        return httpStatus;
    }

    /** Zero when this is not a JSON-RPC error; remote error text is intentionally discarded. */
    public int rpcCode() {
        return rpcCode;
    }

    @Override
    public synchronized Throwable fillInStackTrace() {
        // Stack frames can identify the local call site but are unnecessary for expected transport
        // failures and are relatively expensive. No remote exception/cause is ever retained.
        return this;
    }
}
