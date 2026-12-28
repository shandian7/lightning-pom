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

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import tools.jackson.databind.JsonNode;

/**
 * One JSON-RPC request/response exchange with a streamable-HTTP MCP server.
 *
 * <p>The status mapping, response-body decoding and I/O failure translation live together so a new
 * status rule cannot be added on one path and forgotten on the other. The exchange does not own the
 * session id: it returns the header the server sent, and the client decides whether to keep it.
 */
final class McpRequestExchange {

    private final RemoteMcpEndpoint endpoint;
    private final McpHttpTransport transport;
    private final McpResponseHandling responses;

    McpRequestExchange(RemoteMcpEndpoint endpoint, McpHttpTransport transport, McpResponseHandling responses) {
        this.endpoint = endpoint;
        this.transport = transport;
        this.responses = responses;
    }

    Result request(
            long id,
            String method,
            Map<String, Object> params,
            RemoteMcpCall owner,
            Duration timeout,
            String sessionId,
            String protocolVersion) {
        boolean notification = method.startsWith("notifications/");
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("jsonrpc", "2.0");
        if (!notification) {
            body.put("id", id);
        }
        body.put("method", method);
        body.put("params", params == null ? Map.of() : params);
        McpHttpTransport.Exchange exchange = null;
        try {
            exchange = transport.open(id, owner, endpoint, body, sessionId, protocolVersion, timeout, notification);
            int status = exchange.status();
            McpTransportException refusal = refusal(status);
            if (refusal != null) {
                throw refusal;
            }
            String newSession = exchange.sessionHeader();
            if (status == 202) {
                if (!notification) {
                    throw new McpTransportException(McpTransportException.Category.PROTOCOL, status);
                }
                return new Result(null, newSession);
            }
            if (status != 200) {
                throw new McpTransportException(McpTransportException.Category.PROTOCOL, status);
            }
            return new Result(readBody(exchange, id), newSession);
        } catch (IOException failure) {
            throw translate(failure, exchange, owner);
        } finally {
            if (exchange != null) {
                exchange.close();
            }
        }
    }

    private JsonNode readBody(McpHttpTransport.Exchange exchange, long id) throws IOException {
        String contentType = exchange.contentType();
        if (contentType.contains("text/event-stream")) {
            return responses.readSse(exchange, id);
        }
        if (contentType.contains("application/json")) {
            JsonNode response = McpClientJson.read(exchange.readBoundedBody());
            return responses.validateResponse(response, id);
        }
        throw new McpTransportException(McpTransportException.Category.PROTOCOL);
    }

    private McpTransportException translate(
            IOException failure, McpHttpTransport.Exchange exchange, RemoteMcpCall owner) {
        if (responses.isTooLarge(failure)) {
            return new McpTransportException(McpTransportException.Category.RESPONSE_TOO_LARGE);
        }
        if (owner != null && owner.cancelled()) {
            return new McpTransportException(McpTransportException.Category.CANCELLED);
        }
        if (exchange != null && exchange.activeCall().timedOut()) {
            return new McpTransportException(McpTransportException.Category.TIMEOUT);
        }
        for (Throwable current = failure; current != null; current = current.getCause()) {
            if (current instanceof SocketTimeoutException) {
                return new McpTransportException(McpTransportException.Category.TIMEOUT);
            }
        }
        return new McpTransportException(McpTransportException.Category.UNAVAILABLE);
    }

    private static McpTransportException refusal(int status) {
        if (status >= 300 && status < 400) {
            return new McpTransportException(McpTransportException.Category.REDIRECT_BLOCKED, status);
        }
        if (status == 401 || status == 403) {
            return new McpTransportException(McpTransportException.Category.AUTH, status);
        }
        if (status == 404) {
            return new McpTransportException(McpTransportException.Category.SESSION_EXPIRED, status);
        }
        if (status == 408 || status == 504) {
            return new McpTransportException(McpTransportException.Category.TIMEOUT, status);
        }
        if (status == 429 || status >= 500) {
            return new McpTransportException(McpTransportException.Category.UNAVAILABLE, status);
        }
        if (status < 200 || status >= 300) {
            return new McpTransportException(McpTransportException.Category.REQUEST_REJECTED, status);
        }
        return null;
    }

    record Result(JsonNode body, String sessionId) {}
}
