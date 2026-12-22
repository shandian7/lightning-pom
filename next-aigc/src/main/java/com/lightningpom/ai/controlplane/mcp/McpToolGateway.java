package com.lightningpom.ai.controlplane.mcp;

import com.lightningpom.ai.controlplane.ai.ChatRunContext;
import com.lightningpom.core.security.Principal;
import java.util.List;
import java.util.UUID;

/** The application-facing boundary between model orchestration and tenant-scoped MCP execution. */
public interface McpToolGateway {

    /** Loads only currently enabled, approved and schema-compatible tools. No remote call is required. */
    List<ApprovedMcpTool> loadApproved(Principal caller, List<UUID> serverIds);

    /** Rechecks the server/tool/definition immediately before executing; never retries a call internally. */
    McpToolObservation execute(
            Principal caller,
            ApprovedMcpTool tool,
            String argumentsJson,
            ChatRunContext run,
            String callId,
            int callIndex);

    record ApprovedMcpTool(
            UUID serverId,
            String serverName,
            UUID toolId,
            String remoteName,
            String description,
            java.util.Map<String, Object> inputSchema,
            String definitionSha256) {}

    record McpToolObservation(
            String content, String outputExcerpt, String status, boolean error, long durationMillis) {}
}
