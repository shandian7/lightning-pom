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
package com.lightningpom.platform.controlplane.logging;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * What a wire-provided value becomes before it reaches a log line.
 *
 * <p>A login name is attacker-chosen text; CRLF in it would let one attempt pose as several entries. The label
 * drops control characters rather than escaping them and caps the length, because it is a description of the
 * attempt and not the attempt itself.
 */
class LogLabelsTest {

    @Test
    void anAbsentValueReadsAsEmptyRatherThanAsNull() {
        assertEquals("<empty>", LogLabels.safe(null));
        assertEquals("<empty>", LogLabels.safe(""));
    }

    @Test
    void dropsControlCharactersInsteadOfLettingThemForgeLines() {
        assertEquals("bobassistant", LogLabels.safe("bob\r\nassistant"));
        assertEquals("bob", LogLabels.safe("bob\u0007"));
        assertTrue(LogLabels.safe("bob\r\nassistant").indexOf('\n') < 0);
    }

    @Test
    void capsTheLabelAtSixtyFourPrintableCharacters() {
        String label = LogLabels.safe("a".repeat(200));
        assertEquals(64, label.length());
        assertTrue(label.chars().allMatch(c -> c >= 0x20 && c < 0x7f));
    }

    @Test
    void aValueMadeOnlyOfControlCharactersStillNeedsAName() {
        assertEquals("<unspeakable>", LogLabels.safe("\r\n\u0000"));
    }

    @Test
    void keepsThePrintableTextItWasGiven() {
        assertEquals("alice@example.com", LogLabels.safe("alice@example.com"));
    }
}
