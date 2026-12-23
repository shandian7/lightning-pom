package com.lightningpom.ai.controlplane.ai;

import com.lightningpom.ai.controlplane.mcp.McpToolEvent;
import com.lightningpom.ai.controlplane.mcp.McpToolGateway;
import com.lightningpom.core.security.Principal;
import java.util.Map;

/**
 * One tool the model may call in a chat run. Remote MCP tools adapt an approved catalogue row; built-in tools such
 * as {@code kb_search} implement the same surface without pretending to be an MCP server row.
 */
public interface ChatTool {

    String name();

    String description();

    Map<String, Object> inputSchema();

    String serverId();

    String serverName();

    default boolean builtin() {
        return false;
    }

    McpToolGateway.McpToolObservation execute(
            Principal caller, String argumentsJson, ChatRunContext run, String callId, int callIndex);

    /** Build the event payload a tool start/result carries on SSE. */
    default McpToolEvent event(
            String callId, String status, String arguments, McpToolGateway.McpToolObservation observation) {
        return new McpToolEvent(
                callId,
                serverId(),
                serverName(),
                name(),
                status,
                arguments,
                observation.outputExcerpt(),
                observation.error(),
                observation.durationMillis());
    }
}
