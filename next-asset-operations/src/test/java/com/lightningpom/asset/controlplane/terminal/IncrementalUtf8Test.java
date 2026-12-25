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
package com.lightningpom.asset.controlplane.terminal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

class IncrementalUtf8Test {

    private static final String TEXT = "a中b文c";

    @Test
    void everySplitPointOfAMixedStringStillDecodes() {
        byte[] bytes = TEXT.getBytes(StandardCharsets.UTF_8);
        for (int split = 0; split <= bytes.length; split++) {
            IncrementalUtf8 decoder = new IncrementalUtf8();
            StringBuilder out = new StringBuilder();
            out.append(decoder.decode(Arrays.copyOfRange(bytes, 0, split), split));
            out.append(decoder.decode(Arrays.copyOfRange(bytes, split, bytes.length), bytes.length - split));
            out.append(decoder.flush());
            assertEquals(TEXT, out.toString(), "split at byte " + split);
        }
    }

    @Test
    void aThreeByteCharacterSplitTwoWaysIsStillOneCharacter() {
        byte[] bytes = "中".getBytes(StandardCharsets.UTF_8);
        IncrementalUtf8 decoder = new IncrementalUtf8();

        String first = decoder.decode(Arrays.copyOfRange(bytes, 0, 2), 2);
        String second = decoder.decode(new byte[] {bytes[2]}, 1);

        assertEquals("", first, "an incomplete sequence must not be rendered early");
        assertEquals("中", second);
        assertEquals("", decoder.flush());
    }

    @Test
    void anImpossibleSequenceIsReplacedAtFlush() {
        IncrementalUtf8 decoder = new IncrementalUtf8();

        String decoded = decoder.decode(new byte[] {(byte) 0xFF}, 1);
        String flushed = decoder.flush();

        assertTrue((decoded + flushed).contains("\uFFFD"), decoded + flushed);
    }

    @Test
    void aSequenceThatEndsMidCharacterIsReplacedAtFlush() {
        byte[] bytes = "中".getBytes(StandardCharsets.UTF_8);
        IncrementalUtf8 decoder = new IncrementalUtf8();

        String first = decoder.decode(Arrays.copyOfRange(bytes, 0, 2), 2);
        String flushed = decoder.flush();

        assertEquals("", first, "an incomplete sequence must not be rendered early");
        assertEquals("\uFFFD", flushed, "a tail the remote never finished is replaced, not dropped");
    }
}
