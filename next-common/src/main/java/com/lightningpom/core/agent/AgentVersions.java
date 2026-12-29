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
package com.lightningpom.core.agent;

/**
 * How two agent versions compare.
 *
 * <p>The precheck refuses a package that is not newer than the running agent, and the success verdict
 * compares the offered version with the announced one for equality. Both ends need one answer about
 * what a version string means, and both need it not to be an exception.
 *
 * <p>The shape understood here is the one the delivery actually ships: three numbers and an optional
 * qualifier, as in {@code 1.2.3}, {@code 1.2.3-SNAPSHOT} or {@code 1.2.3-rc.1}. A qualifier marks a
 * build that is <em>before</em> the release it qualifies - {@code 1.2.3-SNAPSHOT} is older than
 * {@code 1.2.3} - which is what makes a snapshot a legitimate {@code from} for the next release and
 * what keeps a release from being installed over itself.
 *
 * <p>A string that is not a version is refused rather than guessed at. The earlier implementation read
 * three numeric segments and threw on anything else, so a caller offering {@code 1.2} got a 500 and a
 * misconfigured minimum version broke <em>every</em> precheck rather than the one that named it.
 */
public final class AgentVersions {

    private AgentVersions() {}

    /**
     * Compares two versions.
     *
     * @return a negative number when {@code left} is older, zero when they are the same, a positive
     *     number when {@code left} is newer
     * @throws IllegalArgumentException when either side is not a version this understands
     */
    public static int compare(String left, String right) {
        Parsed a = parse(left);
        Parsed b = parse(right);
        for (int index = 0; index < 3; index++) {
            if (a.numbers[index] != b.numbers[index]) {
                return Integer.compare(a.numbers[index], b.numbers[index]);
            }
        }
        // Same numbers: a qualified build comes before the plain release it qualifies, and two
        // qualified builds are ordered by their qualifiers so a snapshot and a release candidate
        // are not the same thing.
        if (a.qualifier.isEmpty() && b.qualifier.isEmpty()) {
            return 0;
        }
        if (a.qualifier.isEmpty()) {
            return 1;
        }
        if (b.qualifier.isEmpty()) {
            return -1;
        }
        return a.qualifier.compareTo(b.qualifier);
    }

    /** Whether the string is a version this understands. */
    public static boolean isValid(String value) {
        if (value == null || value.isBlank()) {
            return false;
        }
        try {
            parse(value);
            return true;
        } catch (IllegalArgumentException _) {
            return false;
        }
    }

    /**
     * The major segment of a version. The platform's span check needs "how many major versions apart" and
     * the answer belongs with the grammar rather than in a caller's split.
     *
     * @throws IllegalArgumentException when the value is not a version this understands
     */
    public static int major(String value) {
        return parse(value).numbers[0];
    }

    private static Parsed parse(String value) {
        Qualified qualified = splitQualifier(value);
        int[] numbers = parseNumbers(qualified.text(), value);
        return new Parsed(numbers, qualified.qualifier());
    }

    /** The numbers and the qualifier, split at the first dash; an empty qualifier is refused. */
    private record Qualified(String text, String qualifier) {}

    private static Qualified splitQualifier(String value) {
        if (value == null || value.isBlank()) {
            throw notAVersion(value);
        }
        String text = value.trim();
        int dash = text.indexOf('-');
        if (dash < 0) {
            return new Qualified(text, "");
        }
        String qualifier = text.substring(dash + 1).trim();
        if (qualifier.isEmpty()) {
            throw notAVersion(value);
        }
        return new Qualified(text.substring(0, dash).trim(), qualifier);
    }

    private static int[] parseNumbers(String text, String value) {
        String[] parts = text.split("\\.", -1);
        if (parts.length != 3) {
            throw notAVersion(value);
        }
        int[] numbers = new int[3];
        for (int index = 0; index < 3; index++) {
            String part = parts[index].trim();
            if (part.isEmpty() || !part.chars().allMatch(Character::isDigit)) {
                throw notAVersion(value);
            }
            try {
                numbers[index] = Integer.parseInt(part);
            } catch (NumberFormatException _) {
                throw notAVersion(value);
            }
        }
        return numbers;
    }

    private static IllegalArgumentException notAVersion(String value) {
        return new IllegalArgumentException("not a version: " + value);
    }

    private record Parsed(int[] numbers, String qualifier) {}
}
