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
package com.lightningpom.asset.core.agent;

import com.lightningpom.core.agent.AgentLabel;
import java.util.List;
import java.util.Optional;

/**
 * Which machines a rollout may be offered to, chosen by a machine label.
 *
 * <p>An unnamed cohort lets every machine through - that is the default posture and it stays that way. Naming
 * one splits the fleet for this single decision: machines carrying the label are offered the release, the
 * rest are told they are being held back. That is the canary half of a staged rollout, and it exists because
 * the alternative is pushing to everything at once and finding out afterwards.
 *
 * <p>The gate is one-sided on purpose: a deployment that names a cohort must still be able to roll back out
 * of it. Unset the label to offer to everyone again, including machines that never had it.
 */
public record UpgradeCohort(String key, String value) {

    public static final UpgradeCohort NONE = new UpgradeCohort(null, null);

    public UpgradeCohort {
        key = key == null || key.isBlank() ? null : key.trim();
        value = value == null || value.isBlank() ? null : value.trim();
        if (key == null) {
            value = null;
        }
    }

    /**
     * Parses {@code key} or {@code key=value}; anything else, including an empty string, is no cohort.
     *
     * <p>A label whose key is not a legal one is refused here rather than stored, so a typo cannot quietly
     * hold the whole fleet back while looking configured.
     */
    public static UpgradeCohort parse(String text) {
        if (text == null || text.isBlank()) {
            return NONE;
        }
        int separator = text.indexOf('=');
        String key = separator < 0 ? text.trim() : text.substring(0, separator).trim();
        String value = separator < 0 ? null : text.substring(separator + 1);
        if (key.isEmpty()) {
            return NONE;
        }
        for (int index = 0; index < key.length(); index++) {
            char character = key.charAt(index);
            boolean legal =
                    Character.isLetterOrDigit(character) || character == '.' || character == '-' || character == '_';
            if (!legal || index == 0 && !Character.isLetterOrDigit(character)) {
                throw new IllegalArgumentException("a cohort label key is letters, digits, dots, dashes"
                        + " or underscores, starting with a letter or digit: " + text);
            }
        }
        return new UpgradeCohort(key, value);
    }

    /** Whether a cohort is configured at all. */
    public boolean named() {
        return key != null;
    }

    /** The reason this machine is outside the cohort, or empty when it may be offered. */
    public Optional<String> refuse(List<AgentLabel> labels) {
        if (!named()) {
            return Optional.empty();
        }
        boolean carried = labels.stream()
                .anyMatch(label -> label.key().equals(key)
                        && (value == null || label.value().equals(value)));
        if (carried) {
            return Optional.empty();
        }
        String wanted = value == null ? key : key + "=" + value;
        return Optional.of("this machine is held back by the rollout cohort: it carries no " + wanted
                + " label, and setting the cohort is what decides who receives an upgrade first");
    }
}
