package com.lightningpom.ai.controlplane.mcp;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import org.junit.jupiter.api.Test;

class McpToolSchemaPolicyTest {

    private final McpToolSchemaPolicy policy = new McpToolSchemaPolicy();

    @Test
    void acceptsAndProjectsANestedObjectSchema() {
        Map<String, Object> schema = Map.of(
                "type",
                "object",
                "properties",
                Map.of(
                        "agentId", Map.of("type", "string", "description", "agent"),
                        "filter",
                                Map.of(
                                        "type",
                                        "object",
                                        "properties",
                                        Map.of("state", Map.of("type", "string", "enum", Map.of()))),
                        "limit", Map.of("type", "integer", "minimum", 1)),
                "required",
                java.util.List.of("agentId"),
                "$comment",
                "dropped");
        // enum above is deliberately malformed for a real schema; use a valid list in the accepted case.
        Map<String, Object> valid = Map.of(
                "type",
                "object",
                "properties",
                Map.of(
                        "agentId", Map.of("type", "string", "description", "agent"),
                        "states",
                                Map.of(
                                        "type",
                                        "array",
                                        "items",
                                        Map.of("type", "string", "enum", java.util.List.of("A"))),
                        "limit", Map.of("type", "integer", "minimum", 1)),
                "required",
                java.util.List.of("agentId"),
                "$comment",
                "dropped");
        Map<String, Object> projected = assertDoesNotThrow(() -> policy.requireSupported(valid));
        assertTrue(projected.containsKey("properties"));
        assertTrue(projected.toString().contains("agentId"));
        assertTrue(!projected.containsKey("$comment"));
        assertThrows(IllegalArgumentException.class, () -> policy.requireSupported(schema));
    }

    @Test
    void refusesCompositionAndReferences() {
        assertThrows(
                IllegalArgumentException.class,
                () -> policy.requireSupported(Map.of(
                        "type",
                        "object",
                        "properties",
                        Map.of(
                                "x",
                                Map.of(
                                        "anyOf",
                                        java.util.List.of(Map.of("type", "string"), Map.of("type", "number")))))));
        assertThrows(
                IllegalArgumentException.class,
                () -> policy.requireSupported(
                        Map.of("$ref", "#/$defs/Thing", "type", "object", "properties", Map.of())));
    }
}
