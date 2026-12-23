package com.lightningpom.ai.controlplane.mcp;

/**
 * The tenant's client cache is at its configured ceiling and no idle holder can be evicted because every
 * remaining one still serves an in-flight run. Callers translate this into the stable MCP_CACHE_LIMIT code.
 */
public final class McpCacheLimitException extends RuntimeException {

    public McpCacheLimitException(String message) {
        super(message);
    }
}
