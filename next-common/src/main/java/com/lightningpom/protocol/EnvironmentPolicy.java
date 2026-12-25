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
package com.lightningpom.protocol;

import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * The one rulebook for the environment a peer may ask for.
 *
 * <p>Two frames carry an environment to a machine: the service definition the control plane sends to an agent,
 * and the command dispatch it sends for a script or an ad-hoc command. Both end up as the environment of a
 * process somebody else runs, so both are checked here rather than in whichever of the two records happened to
 * be written first. A check that lives in one of them is a check the other one does not have.
 *
 * <p>The rules are about shape, size and ownership, not about secrecy. The platform's secret-key rule
 * ({@code PASSWORD}, {@code SECRET}, {@code TOKEN}, {@code CREDENTIAL}, {@code PRIVATE_KEY}, {@code ACCESS_KEY},
 * {@code API_KEY}) answers a different question: it keeps a value out of a log. The names that decide what a
 * process actually does - {@code LD_PRELOAD}, {@code LD_LIBRARY_PATH}, {@code JAVA_TOOL_OPTIONS} - carry none of
 * those words, so a leak-shaped rule does not see them at all. A legal name, a bounded size, and a name the
 * platform keeps for itself are what stand between a peer's environment and the loader.
 *
 * <p>The reserved prefix is the platform's own: {@code LIGHTNINGPOM_*} is how this deployment names its settings
 * ({@code LIGHTNINGPOM_SERVER}, {@code LIGHTNINGPOM_MFA_KEY}, {@code LIGHTNINGPOM_APP_HOME}). A peer that sets
 * one does not configure the platform, it renames it from the outside - and the process it starts would then read
 * the peer's value where the operator's was meant to be. The check is case-insensitive because the name is read
 * through Spring's relaxed binding, which does not distinguish {@code LIGHTNINGPOM_SERVER} from
 * {@code lightningpom_server} on the platforms where the environment is not case-sensitive.
 */
public final class EnvironmentPolicy {

    /**
     * How many entries one environment may carry. Sixty-four is the loosest bound the platform already
     * enforced (the pipeline stage's), so a definition that was accepted yesterday is still accepted today.
     */
    public static final int MAX_ENTRIES = 64;

    /** How long one name may be. */
    public static final int MAX_KEY_CHARS = 128;

    /**
     * How long one value may be. A value that fills the whole budget on its own is not a setting, it is a
     * payload wearing a setting's name.
     */
    public static final int MAX_VALUE_CHARS = 4_096;

    /**
     * How long the whole environment may be, names and values together. The per-entry bounds leave a
     * combination that is legal one entry at a time and absurd as a whole; this is the bound that catches it.
     */
    public static final int MAX_TOTAL_CHARS = 262_144;

    /** The prefix the platform keeps for itself; a peer may not set a name that starts with it. */
    public static final String RESERVED_PREFIX = "LIGHTNINGPOM_";

    /**
     * A name a shell can carry: a letter or an underscore, then letters, digits and underscores. Anything else
     * is not a variable name, and a frame that claims to carry one is either broken or hostile.
     */
    private static final Pattern LEGAL_NAME = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");

    private EnvironmentPolicy() {}

    /**
     * Checks one environment and hands back the immutable copy of it.
     *
     * <p>An absent environment is an empty one: "the peer predates the field" is a normal case on a wire, not a
     * malformed frame, and both records that carry an environment say so in their own words.
     *
     * @throws IllegalArgumentException when a name is not legal, a name is reserved, a value is too long or
     *     carries a NUL, or the environment as a whole is over its bounds
     */
    public static Map<String, String> checked(Map<String, String> environment) {
        if (environment == null || environment.isEmpty()) {
            return Map.of();
        }
        if (environment.size() > MAX_ENTRIES) {
            throw new IllegalArgumentException("environment has too many entries");
        }
        int total = 0;
        for (Map.Entry<String, String> entry : environment.entrySet()) {
            String name = entry.getKey();
            if (name == null
                    || name.length() > MAX_KEY_CHARS
                    || !LEGAL_NAME.matcher(name).matches()) {
                throw new IllegalArgumentException("environment keys are shell-safe names");
            }
            if (name.toUpperCase(Locale.ROOT).startsWith(RESERVED_PREFIX)) {
                throw new IllegalArgumentException(
                        "environment names starting with " + RESERVED_PREFIX + " are reserved for the platform");
            }
            String value = entry.getValue();
            if (value == null || value.length() > MAX_VALUE_CHARS) {
                throw new IllegalArgumentException("environment values are bounded");
            }
            if (value.indexOf('\0') >= 0) {
                throw new IllegalArgumentException("environment values cannot contain NUL");
            }
            total += name.length() + value.length();
        }
        if (total > MAX_TOTAL_CHARS) {
            throw new IllegalArgumentException("environment is too large");
        }
        return Map.copyOf(environment);
    }
}
