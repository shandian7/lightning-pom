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

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * An explicit, configurable deny policy for structured command argv (P2#15). This is deliberately a
 * defence-in-depth measure, NOT a security boundary: argv[0] is an executable and any program that receives a
 * shell can reconstitute a denied command (`sh -c`, an absolute path, a variable). The real boundary stays
 * RBAC (OPEN_TERMINAL / DISPATCH_COMMAND) plus the authorized asset or agent row, exactly as required.
 *
 * <p>Off by default. A deployment that wants a speed bump against an operator fat-fingering `mkfs` opts in with
 * a comma-separated list; a refusal is recorded as a `command.rejected` audit event with the reason, so the
 * policy is visible rather than silently swallowing commands. An entry may be one token (`mkfs`) or a short
 * sequence (`rm -rf`); both the executable and the arguments are normalized (basename, lower-case) and a
 * sequence is matched against a contiguous run of argv elements, which closes the trivial path/case dodge
 * without pretending to close the general shell problem.
 */
public final class CommandGuardPolicy {

    private final boolean enabled;
    private final List<List<String>> denied;

    public CommandGuardPolicy(boolean enabled, List<String> deniedEntries) {
        this.enabled = enabled;
        List<List<String>> normalized = new ArrayList<>();
        for (String entry : deniedEntries) {
            List<String> tokens = tokenize(entry);
            if (!tokens.isEmpty()) {
                normalized.add(tokens);
            }
        }
        this.denied = List.copyOf(normalized);
    }

    /** The delivery default: the guard is off unless a deployment configures it. */
    public static CommandGuardPolicy disabled() {
        return new CommandGuardPolicy(false, List.of());
    }

    /**
     * Returns the matched denied entry (its configured spelling, normalized) when argv should be refused,
     * or empty when it may proceed.
     */
    public Optional<String> refusal(List<String> argv) {
        if (!enabled || argv == null) {
            return Optional.empty();
        }
        List<String> parts = argv.stream().map(CommandGuardPolicy::normalize).toList();
        for (List<String> entry : denied) {
            if (containsSequence(parts, entry)) {
                return Optional.of(String.join(" ", entry));
            }
        }
        return Optional.empty();
    }

    private static boolean containsSequence(List<String> parts, List<String> sequence) {
        if (sequence.size() > parts.size()) {
            return false;
        }
        for (int start = 0; start + sequence.size() <= parts.size(); start++) {
            boolean match = true;
            for (int offset = 0; offset < sequence.size(); offset++) {
                if (!sequence.get(offset).equals(parts.get(start + offset))) {
                    match = false;
                    break;
                }
            }
            if (match) {
                return true;
            }
        }
        return false;
    }

    private static List<String> tokenize(String entry) {
        if (entry == null) {
            return List.of();
        }
        List<String> tokens = new ArrayList<>();
        for (String part : entry.trim().split("\\s+")) {
            String token = normalize(part);
            if (!token.isEmpty()) {
                tokens.add(token);
            }
        }
        return List.copyOf(tokens);
    }

    private static String normalize(String raw) {
        if (raw == null) {
            return "";
        }
        String value = raw.trim().toLowerCase(Locale.ROOT);
        int slash = Math.max(value.lastIndexOf('/'), value.lastIndexOf('\\'));
        if (slash >= 0 && slash < value.length() - 1) {
            value = value.substring(slash + 1);
        }
        return value;
    }
}
