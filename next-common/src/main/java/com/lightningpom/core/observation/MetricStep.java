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

import java.util.Locale;

/** The two resolutions the metric history read exposes. */
public enum MetricStep {
    RAW("raw"),
    FIVE_MINUTES("5m");

    private final String wireName;

    MetricStep(String wireName) {
        this.wireName = wireName;
    }

    public String wireName() {
        return wireName;
    }

    public static MetricStep parse(String text) {
        if (text == null) {
            throw new IllegalArgumentException("step must be raw or 5m");
        }
        return switch (text.trim().toLowerCase(Locale.ROOT)) {
            case "raw" -> RAW;
            case "5m" -> FIVE_MINUTES;
            default -> throw new IllegalArgumentException("step must be raw or 5m");
        };
    }
}
