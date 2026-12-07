package com.lightningpom.controlplane.ai;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class AiPropertiesTest {

    @Test
    void catalogHostWideningStillRequiresHttpsAndAbsoluteHost() {
        AiProperties properties = new AiProperties(
                List.of("https://api.openai.com/v1"),
                "gpt-4o-mini",
                30,
                List.of("gpt-4o-mini"),
                "text-embedding-3-small",
                List.of("models.example.com"));

        assertTrue(properties.allowsCatalogBaseUrl("https://models.example.com/v1"));
        assertFalse(properties.allowsCatalogBaseUrl("http://models.example.com/v1"));
        assertFalse(properties.allowsCatalogBaseUrl("https://evil.example.com/v1"));
        assertFalse(properties.allowsCatalogBaseUrl("not a uri"));
        assertFalse(properties.allowsCatalogBaseUrl(null));
    }
}
