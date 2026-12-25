/*
 * Copyright 2026 LightningPom contributors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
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
