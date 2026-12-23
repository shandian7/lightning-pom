package com.lightningpom.protocol;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class OpaqueBytesTest {

    @Test
    void toStringDoesNotLeakMaterial() {
        OpaqueBytes secret = OpaqueBytes.fromHex("deadbeef");
        assertEquals("OpaqueBytes[4 bytes]", secret.toString());
        assertFalse(secret.toString().contains("dead"));
    }

    @Test
    void hexRoundTripsThroughBytes() {
        byte[] raw = {0, 15, -1, 127};
        OpaqueBytes value = OpaqueBytes.of(raw);
        assertEquals("000fff7f", value.toHex());
        assertArrayEquals(raw, value.bytes());
    }

    @Test
    void malformedHexIsRejectedAtConstruction() {
        assertThrows(IllegalArgumentException.class, () -> OpaqueBytes.fromHex("abc"));
        assertThrows(IllegalArgumentException.class, () -> OpaqueBytes.fromHex("zz"));
        assertThrows(IllegalArgumentException.class, () -> OpaqueBytes.fromHex("AB!F"));
    }

    @Test
    void caseIsNormalisedSoWireAndLookupAgree() {
        OpaqueBytes upper = OpaqueBytes.fromHex("ABCD");
        OpaqueBytes lower = OpaqueBytes.fromHex("abcd");
        assertEquals(upper, lower);
        assertEquals(upper.hashCode(), lower.hashCode());
        assertTrue(upper.matchesConstantTime(lower));
    }

    @Test
    void valueSemanticsHoldAcrossCopies() {
        OpaqueBytes a = OpaqueBytes.fromHex("00ff10");
        OpaqueBytes b = OpaqueBytes.fromHex("00ff10");
        OpaqueBytes c = OpaqueBytes.fromHex("00ff11");
        assertEquals(a, b);
        assertNotEquals(a, c);
        assertTrue(a.matchesConstantTime(c) == false);
        assertFalse(a.matchesConstantTime(null));
    }
}
