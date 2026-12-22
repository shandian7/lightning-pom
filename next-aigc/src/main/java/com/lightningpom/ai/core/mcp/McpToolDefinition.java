package com.lightningpom.ai.core.mcp;

/** The reviewed tool definition, its schema and whether it is still present on the server. */
public record McpToolDefinition(
        String description,
        String inputSchemaJson,
        String definitionJson,
        String definitionSha256,
        String annotationsJson,
        boolean present) {}
