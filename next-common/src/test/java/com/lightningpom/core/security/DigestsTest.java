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
package com.lightningpom.core.security;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import org.junit.jupiter.api.Test;

/**
 * The digest format the rest of the platform silently depends on: lower-case 64-character hex over UTF-8, and raw
 * bytes for the two encodings that are not hex.
 *
 * <p>The known-answer vectors are here so a change of encoding, case or width cannot ride along with a refactor of
 * a caller: every stored credential, every audit-chain link and every transfer digest is compared against a value
 * produced by this class.
 */
class DigestsTest {

    @Test
    void aKnownAnswerIsTheLowercaseHexTheColumnsWereSizedFor() {
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", Digests.sha256Hex("abc"));
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", Digests.sha256Hex(""));
        assertEquals(
                "d7a8fbb307d7809469ca9abcb0082e4f8d5651e46d3cdb762d02d0bf37c9e592",
                Digests.sha256Hex("The quick brown fox jumps over the lazy dog"));
    }

    @Test
    void hexIsAlwaysSixtyFourLowercaseCharacters() {
        String hex = Digests.sha256Hex("a-session-token");
        assertEquals(64, hex.length(), "a column declared for a SHA-256 is sixty-four characters wide: " + hex);
        assertEquals(hex.toLowerCase(), hex, "digests are stored lower case: " + hex);
        assertFalse(hex.isBlank());
    }

    @Test
    void aStringIsHashedAsItsUtf8Bytes() {
        String nonAscii = "\u4e2d\u6587-\u00e9";
        assertEquals(
                Digests.sha256Hex(nonAscii.getBytes(StandardCharsets.UTF_8)),
                Digests.sha256Hex(nonAscii),
                "the string overload must be the byte overload of the UTF-8 encoding, not the platform default");
        assertArrayEquals(Digests.sha256(nonAscii.getBytes(StandardCharsets.UTF_8)), Digests.sha256(nonAscii));
    }

    @Test
    void toHexRendersTheRawDigestWithoutChangingIt() {
        byte[] raw = new byte[] {(byte) 0x00, (byte) 0xab, (byte) 0x7f, (byte) 0xff};
        assertEquals("00ab7fff", Digests.toHex(raw), "hex is lower case, two characters per byte, no padding lost");
        assertEquals(Digests.toHex(Digests.sha256("nothing")), Digests.sha256Hex("nothing"));
    }

    @Test
    void streamingTheSameBytesInPiecesIsTheSameDigest() {
        byte[] content = "a file too large to hold as one array".repeat(64).getBytes(StandardCharsets.UTF_8);
        MessageDigest digest = Digests.newSha256();
        digest.update(content, 0, 17);
        digest.update(content, 17, content.length - 17);
        assertEquals(Digests.sha256Hex(content), Digests.toHex(digest.digest()));
        assertEquals("SHA-256", digest.getAlgorithm());
    }
}
