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

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import java.time.Instant;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * One key/value label on a machine. Labels are inventory metadata, not a second name and not a
 * placement constraint: the old single-value {@code groupName} is deliberately not revived.
 */
public record AgentLabel(TenantId tenant, AgentId agentId, String key, String value, Instant updatedAt) {

    public static final int MAX_KEY_CHARS = 64;
    public static final int MAX_VALUE_CHARS = 256;

    /** Letters, digits, dot, dash and underscore; a key that needs spaces is a description, not a label. */
    private static final Pattern KEY = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]*");

    public AgentLabel {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(agentId, "agentId");
        Objects.requireNonNull(updatedAt, "updatedAt");
        if (key == null
                || key.isBlank()
                || key.length() > MAX_KEY_CHARS
                || !KEY.matcher(key).matches()) {
            throw new IllegalArgumentException(
                    "a label key is 1 to " + MAX_KEY_CHARS + " letters, digits, dots, dashes or underscores");
        }
        if (value == null || value.length() > MAX_VALUE_CHARS) {
            throw new IllegalArgumentException(
                    "a label value is required and at most " + MAX_VALUE_CHARS + " characters");
        }
        for (int index = 0; index < value.length(); index++) {
            if (Character.isISOControl(value.charAt(index))) {
                throw new IllegalArgumentException("a label value may not contain control characters");
            }
        }
    }
}
