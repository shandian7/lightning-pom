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
package com.lightningpom.ai.controlplane.controller;

import com.lightningpom.ai.controlplane.ai.AiToolChatException;
import com.lightningpom.ai.controlplane.ai.AiToolsUnsupportedException;
import com.lightningpom.ai.controlplane.mcp.McpCacheLimitException;
import com.lightningpom.ai.controlplane.mcp.McpServerNotFoundException;
import com.lightningpom.ai.controlplane.mcp.McpToolSchemaUnsupportedException;
import com.lightningpom.ai.controlplane.mcp.client.McpTransportException;
import com.lightningpom.core.ai.AiCatalogConflictException;
import com.lightningpom.core.ai.AiCatalogException;
import com.lightningpom.platform.controlplane.error.ErrorView;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** Stable HTTP meanings for MCP configuration and pre-stream chat refusals. */
@RestControllerAdvice
@Order(1)
public class McpExceptionHandler {

    @ExceptionHandler(AiToolsUnsupportedException.class)
    ResponseEntity<ErrorView> toolsUnsupported(AiToolsUnsupportedException e) {
        return ResponseEntity.badRequest()
                .body(new ErrorView("the selected model is not marked for tool calling", "MODEL_TOOLS_UNSUPPORTED"));
    }

    @ExceptionHandler(AiToolChatException.class)
    ResponseEntity<ErrorView> toolChatRefused(AiToolChatException e) {
        HttpStatus status = switch (e.code()) {
            case "NO_APPROVED_MCP_TOOLS", "TOO_MANY_APPROVED_MCP_TOOLS" -> HttpStatus.CONFLICT;
            case "MCP_TOOL_NOT_ALLOWED" -> HttpStatus.FORBIDDEN;
            default -> HttpStatus.BAD_REQUEST;
        };
        return ResponseEntity.status(status).body(new ErrorView(e.getMessage(), e.code()));
    }

    @ExceptionHandler(McpServerNotFoundException.class)
    ResponseEntity<ErrorView> notFound(McpServerNotFoundException e) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(new ErrorView(e.getMessage(), "MCP_SERVER_NOT_FOUND"));
    }

    @ExceptionHandler(AiCatalogException.class)
    ResponseEntity<ErrorView> catalogNotFound(AiCatalogException e) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(new ErrorView(e.getMessage(), "NOT_FOUND"));
    }

    @ExceptionHandler(AiCatalogConflictException.class)
    ResponseEntity<ErrorView> catalogConflict(AiCatalogConflictException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(new ErrorView(e.getMessage(), "NAME_TAKEN"));
    }

    @ExceptionHandler(McpToolSchemaUnsupportedException.class)
    ResponseEntity<ErrorView> schemaUnsupported(McpToolSchemaUnsupportedException e) {
        return ResponseEntity.badRequest()
                .body(new ErrorView("the tool input schema uses unsupported constructs", "TOOL_SCHEMA_UNSUPPORTED"));
    }

    @ExceptionHandler(McpCacheLimitException.class)
    ResponseEntity<ErrorView> cacheLimit(McpCacheLimitException e) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(new ErrorView("the MCP client cache is full for this tenant", "MCP_CACHE_LIMIT"));
    }

    @ExceptionHandler(McpTransportException.class)
    ResponseEntity<ErrorView> transport(McpTransportException e) {
        HttpStatus status = switch (e.category()) {
            case "URL_BLOCKED", "REDIRECT_BLOCKED" -> HttpStatus.BAD_REQUEST;
            case "AUTH" -> HttpStatus.BAD_GATEWAY;
            case "TIMEOUT" -> HttpStatus.GATEWAY_TIMEOUT;
            case "RESPONSE_TOO_LARGE" -> HttpStatus.BAD_GATEWAY;
            default -> HttpStatus.BAD_GATEWAY;
        };
        String code = switch (e.category()) {
            case "URL_BLOCKED" -> "MCP_URL_NOT_ALLOWED";
            case "REDIRECT_BLOCKED" -> "MCP_REDIRECT_BLOCKED";
            case "TIMEOUT" -> "MCP_TOOL_TIMEOUT";
            case "RESPONSE_TOO_LARGE" -> "MCP_RESPONSE_TOO_LARGE";
            case "PROTOCOL" -> "MCP_PROTOCOL_ERROR";
            default -> "MCP_SERVER_UNAVAILABLE";
        };
        return ResponseEntity.status(status).body(new ErrorView("the MCP server request failed", code));
    }
}
