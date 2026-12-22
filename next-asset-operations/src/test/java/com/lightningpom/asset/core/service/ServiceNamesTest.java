package com.lightningpom.asset.core.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

/**
 * The one service-name rule: trimmed, non-empty, bounded, and free of control characters.
 *
 * <p>A name reaches a shell command line and a log line; the same reason {@code LogLabels} drops control
 * characters applies here, and the length bound is the column's rather than a judgement about taste.
 */
class ServiceNamesTest {

    @Test
    void trimsSurroundingWhitespaceAndKeepsTheNameAnOperatorTyped() {
        assertEquals("payment-worker", ServiceNames.require("  payment-worker  "));
        assertEquals("worker 1", ServiceNames.require("worker 1"));
    }

    @Test
    void refusesAnEmptyName() {
        assertThrows(IllegalArgumentException.class, () -> ServiceNames.require(null));
        assertThrows(IllegalArgumentException.class, () -> ServiceNames.require(""));
        assertThrows(IllegalArgumentException.class, () -> ServiceNames.require("   "));
    }

    @Test
    void refusesControlCharactersThatWouldForgeALogLine() {
        assertThrows(IllegalArgumentException.class, () -> ServiceNames.require("worker\n3"));
        assertThrows(IllegalArgumentException.class, () -> ServiceNames.require("wo\u0000rker"));
    }

    @Test
    void refusesANameLongerThanTheColumnItIsStoredIn() {
        String longName = "a".repeat(ServiceNames.MAX_CHARS + 1);
        assertThrows(IllegalArgumentException.class, () -> ServiceNames.require(longName));
        assertEquals(
                ServiceNames.MAX_CHARS,
                ServiceNames.require("a".repeat(ServiceNames.MAX_CHARS)).length());
    }
}
