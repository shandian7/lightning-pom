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
package com.lightningpom.core.observation;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/**
 * How many abort instructions the most recent prune dropped.
 *
 * <p>Replacing rather than accumulating is what makes the number readable - two passes are two events, and a
 * total would hide which one just happened. A negative count is not a thing a pass can report, so it reads as
 * zero rather than as a hole in the arithmetic.
 */
class ExpiredInstructionCounterTest {

    @Test
    void reportsTheLastPassAndReplacesItWithTheNextOne() {
        ExpiredInstructionCounter counter = new ExpiredInstructionCounter();
        assertEquals(0, counter.lastPass());

        counter.record(3);
        assertEquals(3, counter.lastPass());

        counter.record(1);
        assertEquals(1, counter.lastPass());
    }

    @Test
    void treatsANegativeCountAsNoDrops() {
        ExpiredInstructionCounter counter = new ExpiredInstructionCounter();
        counter.record(-5);
        assertEquals(0, counter.lastPass());
    }
}
