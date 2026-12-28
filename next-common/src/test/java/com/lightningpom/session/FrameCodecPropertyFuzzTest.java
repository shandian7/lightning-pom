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

import com.lightningpom.protocol.MsgType;
import com.lightningpom.protocol.ProtocolVersion;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * Deterministic, seeded property-based / fuzz tests for the agent wire codec: every generated
 * frame header and body survives an encode/decode round trip unchanged, arbitrary text either
 * decodes cleanly or fails with the declared frame exception, and oversized frames are refused.
 */
class FrameCodecPropertyFuzzTest {

    private static final int CASES = 150;
    private static final long SEED = 0x4643_4F44_4520_2026L;

    @Test
    void everyGeneratedHeaderAndBodyRoundTripsUnchanged() {
        FrameCodec codec = new FrameCodec();
        Random random = new Random(SEED);
        MsgType[] types = MsgType.values();
        for (int i = 0; i < CASES; i++) {
            ProtocolVersion version = new ProtocolVersion(2, random.nextInt(4));
            MsgType type = types[random.nextInt(types.length)];
            long seq = random.nextLong(0, Long.MAX_VALUE);
            Instant issuedAt = Instant.ofEpochSecond(random.nextLong(0, 2_000_000_000L));
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("text", "case-" + i);
            body.put("count", random.nextInt(1_000_000));
            body.put("flag", random.nextBoolean());
            String encoded = codec.encode(version, type, seq, issuedAt, body);
            DecodedFrame decoded = codec.decode(encoded);
            assertEquals(version, decoded.version(), "version of frame " + i);
            assertEquals(type, decoded.type(), "type of frame " + i);
            assertEquals(seq, decoded.seq(), "seq of frame " + i);
            assertEquals(issuedAt, decoded.issuedAt(), "issuedAt of frame " + i);
            assertNotNull(decoded.body(), "body of frame " + i);
            assertEquals("case-" + i, decoded.body().get("text").asText());
            assertEquals(body.get("count"), decoded.body().get("count").asInt());
            assertEquals(body.get("flag"), decoded.body().get("flag").asBoolean());
        }
    }

    @Test
    void arbitraryTextOnlyFailsWithDeclaredFrameExceptions() {
        FrameCodec codec = new FrameCodec();
        Random random = new Random(SEED + 1);
        String alphabet = "0123456789abcdef {},:\"[]+-truefalsnul";
        for (int i = 0; i < CASES * 2; i++) {
            int length = random.nextInt(200);
            StringBuilder source = new StringBuilder(length);
            for (int c = 0; c < length; c++) {
                source.append(alphabet.charAt(random.nextInt(alphabet.length())));
            }
            try {
                codec.decode(source.toString());
            } catch (InvalidFrameException expected) {
                assertNotNull(expected.getMessage());
            }
        }
    }

    @Test
    void framesBeyondTheCharacterLimitAreAlwaysRefused() {
        FrameCodec codec = new FrameCodec();
        String oversized = "{\"major\":2,\"minor\":0,\"type\":5,\"seq\":1,\"issuedAt\":1,\"body\":\""
                + "x".repeat(FrameCodec.MAX_FRAME_CHARS) + "\"}";
        assertThrows(InvalidFrameException.class, () -> codec.decode(oversized));
    }
}
