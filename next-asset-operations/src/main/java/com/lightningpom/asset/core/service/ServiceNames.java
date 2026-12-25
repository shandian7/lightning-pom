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

/** The one service-name rule: trimmed, non-empty, at most 128 characters, no control characters. */
public final class ServiceNames {

    public static final int MAX_CHARS = 128;

    private ServiceNames() {}

    public static String require(String name) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("a service name is required");
        }
        String trimmed = name.trim();
        if (trimmed.length() > MAX_CHARS) {
            throw new IllegalArgumentException("a service name is at most " + MAX_CHARS + " characters");
        }
        if (trimmed.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("a service name must not contain control characters");
        }
        return trimmed;
    }
}
