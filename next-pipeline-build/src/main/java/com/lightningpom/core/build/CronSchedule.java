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

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.BitSet;

/**
 * A five-field cron expression (minute, hour, day-of-month, month, day-of-week), parsed here rather than
 * delegated to Spring: the build domain is framework-free, and the scheduler needs the same rule the
 * configuration validated at write time.
 *
 * <p>Supported syntax is deliberately small: {@code *}, a number, a range {@code a-b}, a list of those,
 * and a step suffix ({@code *\/n}, {@code a-b/n}). Sunday is both 0 and 7, as in Vixie cron. When both
 * day fields are restricted the match follows Vixie cron: either day field may match.
 */
public final class CronSchedule {

    /** The column's width and the parser's ceiling are one number: the database never stores what cannot run. */
    public static final int MAX_CHARS = 128;

    private static final int SEARCH_YEARS = 5;

    private final BitSet minutes;
    private final BitSet hours;
    private final BitSet daysOfMonth;
    private final BitSet months;
    private final BitSet daysOfWeek;
    private final boolean dayOfMonthRestricted;
    private final boolean dayOfWeekRestricted;

    private CronSchedule(
            BitSet minutes,
            BitSet hours,
            BitSet daysOfMonth,
            BitSet months,
            BitSet daysOfWeek,
            boolean dayOfMonthRestricted,
            boolean dayOfWeekRestricted) {
        this.minutes = minutes;
        this.hours = hours;
        this.daysOfMonth = daysOfMonth;
        this.months = months;
        this.daysOfWeek = daysOfWeek;
        this.dayOfMonthRestricted = dayOfMonthRestricted;
        this.dayOfWeekRestricted = dayOfWeekRestricted;
    }

    public static CronSchedule parse(String expression) {
        if (expression == null || expression.isBlank()) {
            throw new IllegalArgumentException("a cron expression is required");
        }
        String trimmed = expression.trim();
        if (trimmed.length() > MAX_CHARS) {
            throw new IllegalArgumentException("a cron expression is at most " + MAX_CHARS + " characters");
        }
        String[] fields = trimmed.split("\\s+");
        if (fields.length != 5) {
            throw new IllegalArgumentException("a cron expression has five fields, got " + fields.length);
        }
        BitSet minutes = field(fields[0], 0, 59, "minute");
        BitSet hours = field(fields[1], 0, 23, "hour");
        BitSet daysOfMonth = field(fields[2], 1, 31, "day-of-month");
        BitSet months = field(fields[3], 1, 12, "month");
        BitSet daysOfWeek = field(fields[4], 0, 7, "day-of-week");
        if (daysOfWeek.get(7)) {
            daysOfWeek.set(0);
            daysOfWeek.clear(7);
        }
        return new CronSchedule(
                minutes, hours, daysOfMonth, months, daysOfWeek, !fields[2].equals("*"), !fields[4].equals("*"));
    }

    /** The first occurrence strictly after {@code after}, in the given zone. */
    public Instant nextAfter(Instant after, ZoneId zone) {
        ZonedDateTime candidate = after.atZone(zone).withSecond(0).withNano(0).plusMinutes(1);
        ZonedDateTime limit = candidate.plusYears(SEARCH_YEARS);
        while (candidate.isBefore(limit)) {
            if (matches(candidate)) {
                return candidate.toInstant();
            }
            candidate = candidate.plusMinutes(1);
        }
        throw new IllegalStateException("the cron expression has no occurrence within " + SEARCH_YEARS + " years");
    }

    private boolean matches(ZonedDateTime at) {
        if (!minutes.get(at.getMinute()) || !hours.get(at.getHour()) || !months.get(at.getMonthValue())) {
            return false;
        }
        boolean dom = daysOfMonth.get(at.getDayOfMonth());
        boolean dow = daysOfWeek.get(at.getDayOfWeek().getValue() % 7);
        if (dayOfMonthRestricted && dayOfWeekRestricted) {
            return dom || dow;
        }
        if (dayOfMonthRestricted) {
            return dom;
        }
        if (dayOfWeekRestricted) {
            return dow;
        }
        return true;
    }

    private static BitSet field(String text, int min, int max, String name) {
        BitSet bits = new BitSet(max + 1);
        for (String piece : text.split(",", -1)) {
            if (piece.isEmpty()) {
                throw new IllegalArgumentException("an empty " + name + " list item");
            }
            Span span = span(piece, min, max, name);
            for (int value = span.from(); value <= span.to(); value += span.step()) {
                bits.set(value);
            }
        }
        if (bits.isEmpty()) {
            throw new IllegalArgumentException("a " + name + " field matches nothing");
        }
        return bits;
    }

    /** One comma-separated list item resolved to the inclusive value span its step walks. */
    private record Span(int from, int to, int step) {}

    private static Span span(String piece, int min, int max, String name) {
        String range = piece;
        int step = 1;
        int slash = piece.indexOf('/');
        if (slash >= 0) {
            range = piece.substring(0, slash);
            step = number(piece.substring(slash + 1), 1, max, name + " step");
        }
        if (range.equals("*")) {
            return new Span(min, max, step);
        }
        int dash = range.indexOf('-');
        if (dash < 0) {
            int from = number(range, min, max, name);
            return new Span(from, from, step);
        }
        int from = number(range.substring(0, dash), min, max, name);
        int to = number(range.substring(dash + 1), min, max, name);
        if (from > to) {
            throw new IllegalArgumentException("a " + name + " range starts after it ends: " + range);
        }
        return new Span(from, to, step);
    }

    private static int number(String text, int min, int max, String name) {
        try {
            int value = Integer.parseInt(text);
            if (value < min || value > max) {
                throw new IllegalArgumentException(
                        "a " + name + " is between " + min + " and " + max + ", got " + value);
            }
            return value;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("a " + name + " is a number, got '" + text + "'", e);
        }
    }
}
