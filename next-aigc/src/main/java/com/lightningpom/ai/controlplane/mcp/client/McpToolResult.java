package com.lightningpom.ai.controlplane.mcp.client;

/**
 * Normalized tool output. {@code text} is model-facing and already truncated; {@code excerptMasked}
 * is suitable for a bounded SSE display after recursive key masking. Structured content is kept as
 * an opaque JSON-safe map and is never treated as instructions.
 */
public record McpToolResult(
        String text,
        String excerptMasked,
        Object structuredContent,
        boolean error,
        boolean truncated,
        String rpcErrorCode) {

    public static McpToolResult failure(String safeCode, String text) {
        return new McpToolResult(text, text, null, true, false, safeCode);
    }
}
