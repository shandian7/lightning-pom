package com.lightningpom.ai.controlplane.mcp;

/**
 * A server or tool that does not exist for the caller's tenant.
 *
 * <p>Cross-tenant and genuinely missing rows answer the same way, so a caller cannot probe another
 * tenant's configuration by watching the status code.
 */
public class McpServerNotFoundException extends RuntimeException {

    public McpServerNotFoundException(String message) {
        super(message);
    }
}
