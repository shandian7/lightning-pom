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

import com.lightningpom.ai.controlplane.mcp.McpJson;
import com.lightningpom.ai.controlplane.mcp.McpProtocol;
import com.lightningpom.ai.controlplane.mcp.McpSessionStore;
import com.lightningpom.ai.controlplane.mcp.McpTokenFilter;
import com.lightningpom.ai.controlplane.mcp.McpToolRegistry;
import com.lightningpom.ai.controlplane.mcp.McpWriteToolRegistry;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.system.InstalledVersion;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Streamable HTTP MCP. One JSON-RPC 2.0 document in; one document out as JSON or as a single SSE
 * {@code message} event when the client asks for {@code text/event-stream}. {@code initialize} mints an
 * {@code Mcp-Session-Id} and every later request must carry it, which is the session half of the transport.
 * A notification (no id, or a {@code notifications/...} method) is accepted with an empty 202, as the
 * Streamable HTTP transport requires.
 *
 * <p>The server offers no server-initiated stream: this surface is request/response, and a GET is not mapped.
 */
@RestController
@RequestMapping("/api/v1/mcp")
public class McpController {

    /** The jar this delivery is packaged as (the repackage appends {@code -exec}). */
    private static final Pattern VERSIONED_JAR = Pattern.compile("next-control-plane-(.+?)(?:-exec)?\\.jar");

    private static final String VERSION_FALLBACK = "dev";

    private final McpToolRegistry tools;
    private final McpWriteToolRegistry writes;
    private final McpSessionStore sessions;
    private final Clock clock;

    public McpController(McpToolRegistry tools, McpWriteToolRegistry writes, McpSessionStore sessions, Clock clock) {
        this.tools = tools;
        this.writes = writes;
        this.sessions = sessions;
        this.clock = clock;
    }

    @PostMapping(
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = {MediaType.APPLICATION_JSON_VALUE, MediaType.TEXT_EVENT_STREAM_VALUE})
    public void handle(
            @RequestBody String body,
            @AuthenticationPrincipal Principal caller,
            HttpServletRequest request,
            HttpServletResponse response)
            throws IOException {
        McpProtocol.Request rpc;
        try {
            rpc = McpJson.read(body, McpProtocol.Request.class);
        } catch (Exception malformed) {
            write(response, request, McpProtocol.Response.failed(null, -32700, "parse error"));
            return;
        }
        if (rpc == null || !"2.0".equals(rpc.jsonrpc()) || rpc.method() == null) {
            write(
                    response,
                    request,
                    McpProtocol.Response.failed(rpc == null ? null : rpc.id(), -32600, "invalid request"));
            return;
        }
        Object id = rpc.id();
        if ("initialize".equals(rpc.method())) {
            String sessionId = sessions.create(caller.tenant(), clientId(request), clock.instant());
            response.setHeader(McpSessionStore.HEADER, sessionId);
            write(response, request, McpProtocol.Response.ok(id, initialize()));
            return;
        }
        if (sessions.find(sessionId(request), caller.tenant(), clientId(request), clock.instant())
                .isEmpty()) {
            response.setStatus(HttpServletResponse.SC_BAD_REQUEST);
            write(
                    response,
                    request,
                    McpProtocol.Response.failed(id, -32000, "Mcp-Session-Id is required and must name this client"));
            return;
        }
        // A JSON-RPC notification has no answer. Streamable HTTP answers 202 with no body, which is what a
        // client sends after initialize and what it expects before it starts listing tools.
        if (id == null || rpc.method().startsWith("notifications/")) {
            response.setStatus(HttpServletResponse.SC_ACCEPTED);
            return;
        }
        switch (rpc.method()) {
            case "ping" -> write(response, request, McpProtocol.Response.ok(id, Map.of()));
            case "tools/list" -> write(response, request, McpProtocol.Response.ok(id, Map.of("tools", allTools())));
            case "tools/call" -> write(response, request, call(id, rpc.params(), caller, request));
            default -> write(response, request, McpProtocol.Response.failed(id, -32601, "method not found"));
        }
    }

    private McpProtocol.Response call(
            Object id, Map<String, Object> params, Principal caller, HttpServletRequest request) {
        if (params == null || !(params.get("name") instanceof String name)) {
            return McpProtocol.Response.failed(id, -32602, "tools/call needs a tool name");
        }
        Object arguments = params.get("arguments");
        @SuppressWarnings("unchecked")
        Map<String, Object> args = arguments instanceof Map<?, ?> map ? (Map<String, Object>) map : Map.of();
        String clientId = clientId(request);
        try {
            McpProtocol.CallResult result = writes.has(name)
                    ? writes.call(name, caller, clientId, args)
                    : tools.call(name, caller, "mcp:" + clientId, args);
            return McpProtocol.Response.ok(id, result);
        } catch (Exception refused) {
            return McpProtocol.Response.ok(id, McpProtocol.CallResult.failed(refused.getMessage()));
        }
    }

    private List<McpProtocol.Tool> allTools() {
        List<McpProtocol.Tool> all = new ArrayList<>(tools.tools());
        all.addAll(writes.tools());
        return all;
    }

    private static String sessionId(HttpServletRequest request) {
        return request.getHeader(McpSessionStore.HEADER);
    }

    private static String clientId(HttpServletRequest request) {
        return String.valueOf(request.getAttribute(McpTokenFilter.CLIENT_ATTRIBUTE));
    }

    private static void write(HttpServletResponse response, HttpServletRequest request, McpProtocol.Response payload)
            throws IOException {
        String json = McpJson.write(payload);
        String accept = request.getHeader(HttpHeaders.ACCEPT);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        if (accept != null && accept.contains(MediaType.TEXT_EVENT_STREAM_VALUE)) {
            response.setContentType(MediaType.TEXT_EVENT_STREAM_VALUE);
            response.getWriter().write("event: message\ndata: " + json + "\n\n");
        } else {
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            response.getWriter().write(json);
        }
    }

    private static Map<String, Object> initialize() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("protocolVersion", "2025-06-18");
        result.put("capabilities", Map.of("tools", Map.of("listChanged", false)));
        result.put(
                "serverInfo",
                Map.of(
                        "name",
                        "lightningpom",
                        "version",
                        InstalledVersion.current(McpController.class, VERSIONED_JAR, VERSION_FALLBACK)));
        return result;
    }
}
