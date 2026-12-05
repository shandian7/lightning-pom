package com.lightningpom.controlplane.controller;

import com.lightningpom.controlplane.mcp.McpJson;
import com.lightningpom.controlplane.mcp.McpProtocol;
import com.lightningpom.controlplane.mcp.McpTokenFilter;
import com.lightningpom.controlplane.mcp.McpToolRegistry;
import com.lightningpom.controlplane.mcp.McpWriteToolRegistry;
import com.lightningpom.core.security.Principal;
import jakarta.servlet.http.HttpServletRequest;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Streamable HTTP MCP: one JSON-RPC 2.0 document in, one document out. The transport is deliberately small -
 * initializing, listing tools and calling one tool are the whole protocol this server claims.
 */
@RestController
@RequestMapping("/api/v1/mcp")
public class McpController {

    private final McpToolRegistry tools;
    private final McpWriteToolRegistry writes;

    public McpController(McpToolRegistry tools, McpWriteToolRegistry writes) {
        this.tools = tools;
        this.writes = writes;
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public String handle(
            @RequestBody String body, @AuthenticationPrincipal Principal caller, HttpServletRequest request) {
        McpProtocol.Request rpc;
        try {
            rpc = McpJson.read(body, McpProtocol.Request.class);
        } catch (Exception malformed) {
            return McpJson.write(McpProtocol.Response.failed(null, -32700, "parse error"));
        }
        if (rpc == null || !"2.0".equals(rpc.jsonrpc()) || rpc.method() == null) {
            return McpJson.write(McpProtocol.Response.failed(rpc == null ? null : rpc.id(), -32600, "invalid request"));
        }
        Object id = rpc.id();
        return switch (rpc.method()) {
            case "initialize" -> McpJson.write(McpProtocol.Response.ok(id, initialize()));
            case "ping" -> McpJson.write(McpProtocol.Response.ok(id, Map.of()));
            case "tools/list" -> McpJson.write(McpProtocol.Response.ok(id, Map.of("tools", allTools())));
            case "tools/call" -> call(id, rpc.params(), caller, request);
            default -> McpJson.write(McpProtocol.Response.failed(id, -32601, "method not found"));
        };
    }

    private String call(Object id, Map<String, Object> params, Principal caller, HttpServletRequest request) {
        if (params == null || !(params.get("name") instanceof String name)) {
            return McpJson.write(McpProtocol.Response.failed(id, -32602, "tools/call needs a tool name"));
        }
        Object arguments = params.get("arguments");
        @SuppressWarnings("unchecked")
        Map<String, Object> args = arguments instanceof Map<?, ?> map ? (Map<String, Object>) map : Map.of();
        String clientId = String.valueOf(request.getAttribute(McpTokenFilter.CLIENT_ATTRIBUTE));
        try {
            McpProtocol.CallResult result = writes.has(name)
                    ? writes.call(name, caller, clientId, args)
                    : tools.call(name, caller, "mcp:" + clientId, args);
            return McpJson.write(McpProtocol.Response.ok(id, result));
        } catch (Exception refused) {
            return McpJson.write(McpProtocol.Response.ok(id, McpProtocol.CallResult.failed(refused.getMessage())));
        }
    }

    private java.util.List<McpProtocol.Tool> allTools() {
        java.util.List<McpProtocol.Tool> all = new java.util.ArrayList<>(tools.tools());
        all.addAll(writes.tools());
        return all;
    }

    private static Map<String, Object> initialize() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("protocolVersion", "2025-06-18");
        result.put("capabilities", Map.of("tools", Map.of("listChanged", false)));
        result.put("serverInfo", Map.of("name", "lightningpom", "version", "0.2.2"));
        return result;
    }
}
