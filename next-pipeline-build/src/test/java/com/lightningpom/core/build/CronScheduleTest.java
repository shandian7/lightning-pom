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
package com.lightningpom.core.build;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Instant;
import java.time.ZoneId;
import org.junit.jupiter.api.Test;

class CronScheduleTest {

    private static final ZoneId UTC = ZoneId.of("UTC");

    @Test
    void aStepFiresOnTheNextMatchingMinute() {
        assertEquals(
                Instant.parse("2026-11-14T10:05:00Z"),
                CronSchedule.parse("*/5 * * * *").nextAfter(Instant.parse("2026-11-14T10:02:30Z"), UTC));
    }

    @Test
    void aWeekdayExpressionSkipsTheWeekend() {
        // 2026-11-13 is a Friday; the next weekday 09:00 is Monday the 16th.
        assertEquals(
                Instant.parse("2026-11-16T09:00:00Z"),
                CronSchedule.parse("0 9 * * 1-5").nextAfter(Instant.parse("2026-11-13T10:00:00Z"), UTC));
    }

    @Test
    void sundayIsBothZeroAndSeven() {
        Instant friday = Instant.parse("2026-11-13T10:00:00Z");
        assertEquals(
                Instant.parse("2026-11-15T12:00:00Z"),
                CronSchedule.parse("0 12 * * 0").nextAfter(friday, UTC));
        assertEquals(
                Instant.parse("2026-11-15T12:00:00Z"),
                CronSchedule.parse("0 12 * * 7").nextAfter(friday, UTC));
    }

    @Test
    void aMonthDayWalksIntoTheNextMonth() {
        assertEquals(
                Instant.parse("2026-12-01T00:00:00Z"),
                CronSchedule.parse("0 0 1 * *").nextAfter(Instant.parse("2026-11-14T00:00:00Z"), UTC));
    }

    @Test
    void aListAndARangeCompose() {
        assertEquals(
                Instant.parse("2026-11-14T10:30:00Z"),
                CronSchedule.parse("15,30,45 10 * * *").nextAfter(Instant.parse("2026-11-14T10:16:00Z"), UTC));
    }

    @Test
    void malformedExpressionsAreRefused() {
        assertThrows(IllegalArgumentException.class, () -> CronSchedule.parse(null));
        assertThrows(IllegalArgumentException.class, () -> CronSchedule.parse(""));
        assertThrows(IllegalArgumentException.class, () -> CronSchedule.parse("* * * *"));
        assertThrows(IllegalArgumentException.class, () -> CronSchedule.parse("60 * * * *"));
        assertThrows(IllegalArgumentException.class, () -> CronSchedule.parse("* 24 * * *"));
        assertThrows(IllegalArgumentException.class, () -> CronSchedule.parse("* * 0 * *"));
        assertThrows(IllegalArgumentException.class, () -> CronSchedule.parse("* * * 13 *"));
        assertThrows(IllegalArgumentException.class, () -> CronSchedule.parse("* * * * 8"));
        assertThrows(IllegalArgumentException.class, () -> CronSchedule.parse("*/0 * * * *"));
        assertThrows(IllegalArgumentException.class, () -> CronSchedule.parse("5-1 * * * *"));
    }
}
