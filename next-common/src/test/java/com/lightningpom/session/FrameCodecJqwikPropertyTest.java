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
package com.lightningpom.session;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.protocol.MsgType;
import com.lightningpom.protocol.ProtocolVersion;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;
import net.jqwik.api.constraints.IntRange;
import net.jqwik.api.constraints.LongRange;
import org.junit.jupiter.api.Test;

/**
 * Jqwik property-based tests for the agent wire codec: shrinking generators try hundreds of
 * combinations and, on a counterexample, shrink it to the smallest failing input. The fixed-seed
 * {@link FrameCodecPropertyFuzzTest} stays alongside as a zero-dependency floor.
 */
class FrameCodecJqwikPropertyTest {

    private static final String WIRE_ALPHABET = "0123456789abcdef {},:\"[]+-truefalsnul";

    @Test
    void fixedSeedFloorStillRoundTrips() {
        FrameCodec codec = new FrameCodec();
        String encoded =
                codec.encode(new ProtocolVersion(2, 0), MsgType.values()[0], 1L, Instant.ofEpochSecond(1), Map.of());
        assertEquals(1L, codec.decode(encoded).seq());
    }

    @Property(tries = 200)
    void generatedHeaderAndBodyRoundTripUnchanged(
            @ForAll @IntRange(min = 0, max = 9) int minor,
            @ForAll MsgType type,
            @ForAll @LongRange(min = 0) long seq,
            @ForAll @LongRange(min = 0, max = 2_000_000_000L) long epochSecond,
            @ForAll("shortText") String text,
            @ForAll @IntRange(min = 0, max = 1_000_000) int count,
            @ForAll boolean flag) {
        FrameCodec codec = new FrameCodec();
        ProtocolVersion version = new ProtocolVersion(2, minor);
        Instant issuedAt = Instant.ofEpochSecond(epochSecond);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("text", text);
        body.put("count", count);
        body.put("flag", flag);

        DecodedFrame decoded = codec.decode(codec.encode(version, type, seq, issuedAt, body));
        assertEquals(version, decoded.version());
        assertEquals(type, decoded.type());
        assertEquals(seq, decoded.seq());
        assertEquals(issuedAt, decoded.issuedAt());
        assertNotNull(decoded.body());
        assertEquals(text, decoded.body().get("text").asText());
        assertEquals(count, decoded.body().get("count").asInt());
        assertEquals(flag, decoded.body().get("flag").asBoolean());
    }

    @Property(tries = 300)
    void arbitraryWireTextOnlyFailsWithDeclaredFrameException(@ForAll("wireText") String text) {
        FrameCodec codec = new FrameCodec();
        try {
            DecodedFrame decoded = codec.decode(text);
            assertNotNull(decoded);
        } catch (InvalidFrameException expected) {
            assertNotNull(expected.getMessage());
        }
    }

    @Property(tries = 50)
    void framesBeyondTheCharacterLimitAreAlwaysRefused(@ForAll @IntRange(min = 0, max = 512) int extra) {
        FrameCodec codec = new FrameCodec();
        String oversized = "{\"major\":2,\"minor\":0,\"type\":5,\"seq\":1,\"issuedAt\":1,\"body\":\""
                + "x".repeat(FrameCodec.MAX_FRAME_CHARS + extra) + "\"}";
        assertTrue(oversized.length() > FrameCodec.MAX_FRAME_CHARS);
        assertThrows(InvalidFrameException.class, () -> codec.decode(oversized));
    }

    @Provide
    Arbitrary<String> shortText() {
        return Arbitraries.strings().alpha().ofMinLength(1).ofMaxLength(40);
    }

    @Provide
    Arbitrary<String> wireText() {
        return Arbitraries.integers()
                .between(0, WIRE_ALPHABET.length() - 1)
                .map(index -> String.valueOf(WIRE_ALPHABET.charAt(index)))
                .list()
                .ofMinSize(0)
                .ofMaxSize(200)
                .map(chars -> String.join("", chars));
    }

    @Test
    void providerAlphabetIsBounded() {
        assertTrue(wireText().sample().length() <= 200);
        assertTrue(!shortText().sample().isEmpty());
    }
}
