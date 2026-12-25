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
