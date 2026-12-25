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
 * The count of audit rows this instance lost.
 *
 * <p>Cumulative and never replaced: a later, smaller number must not erase an earlier loss, which is why the
 * operations page can say "this instance has lost N since it started" and nothing more.
 */
class AuditGapCounterTest {

    @Test
    void countsEveryLossAndStartsAtZero() {
        AuditGapCounter gaps = new AuditGapCounter();
        assertEquals(0, gaps.count());
        gaps.record();
        gaps.record();
        assertEquals(2, gaps.count());
    }
}
