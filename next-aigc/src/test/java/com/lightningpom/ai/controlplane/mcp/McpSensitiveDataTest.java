package com.lightningpom.ai.controlplane.mcp;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class McpSensitiveDataTest {

    @Test
    void masksSensitiveKeysRecursivelyAndKeepsOtherArguments() {
        String masked = McpSensitiveData.maskJson(
                "{\"q\":\"ops\",\"nested\":{\"Authorization\":\"Bearer abc\",\"limit\":2}}", 10_000);
        assertTrue(masked.contains("ops"));
        assertTrue(masked.contains("***"));
        assertFalse(masked.contains("Bearer abc"));
    }

    @Test
    void invalidJsonNeverEchoesRawModelText() {
        String masked = McpSensitiveData.maskJson("token=very-secret", 10_000);
        assertFalse(masked.contains("very-secret"));
    }

    @Test
    void masksBearerAndCredentialLikeOutput() {
        String masked = McpSensitiveData.maskExcerpt("Authorization: Bearer abc.def token=xyz", 2_000);
        assertFalse(masked.contains("abc.def"));
        assertFalse(masked.contains("xyz"));
    }
}
