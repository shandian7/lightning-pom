package com.lightningpom.ai.controlplane.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class AiPropertiesTest {

    @Test
    void savedEndpointsOnlyNeedToParseAsAbsoluteUris() {
        AiProperties properties = new AiProperties(30);

        assertTrue(properties.isValidBaseUrl("https://models.example.com/v1"));
        assertTrue(properties.isValidBaseUrl("http://internal.example.com/v1"));
        assertTrue(properties.isValidBaseUrl("http://localhost:11434/v1"));
        assertFalse(properties.isValidBaseUrl("not a uri"));
        assertFalse(properties.isValidBaseUrl(""));
        assertFalse(properties.isValidBaseUrl(null));
    }

    @Test
    void theCallTimeoutKeepsASaneDefault() {
        assertEquals(30, new AiProperties(0).timeoutSeconds());
        assertEquals(45, new AiProperties(45).timeoutSeconds());
    }
}
