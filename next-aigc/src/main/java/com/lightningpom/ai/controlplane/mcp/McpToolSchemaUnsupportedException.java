package com.lightningpom.ai.controlplane.mcp;

/**
 * A tool was submitted for approval although its input schema uses constructs the model projection does not
 * support. The answer carries the stable TOOL_SCHEMA_UNSUPPORTED code; the policy's raw findings stay in the
 * server log so no remote-controlled text reaches the console.
 */
public final class McpToolSchemaUnsupportedException extends RuntimeException {

    public McpToolSchemaUnsupportedException() {
        super("the tool input schema uses unsupported constructs");
    }
}
