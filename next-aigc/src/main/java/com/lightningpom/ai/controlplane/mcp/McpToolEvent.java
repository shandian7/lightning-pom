package com.lightningpom.ai.controlplane.mcp;

/** A bounded, secret-masked tool event suitable for the browser and audit-free live trace. */
public record McpToolEvent(
        String callId,
        String serverId,
        String serverName,
        String toolName,
        String status,
        String argumentsMasked,
        String outputExcerptMasked,
        boolean isError,
        long durationMillis) {

    public static McpToolEvent started(
            String callId, String serverId, String serverName, String toolName, String argumentsMasked) {
        return new McpToolEvent(callId, serverId, serverName, toolName, "RUNNING", argumentsMasked, null, false, 0);
    }

    public McpToolEvent finished(String status, String output, boolean error, long millis) {
        return new McpToolEvent(callId, serverId, serverName, toolName, status, argumentsMasked, output, error, millis);
    }
}
