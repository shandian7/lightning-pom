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

import java.time.Duration;

/** The two retention windows the daily cleanup reads. Defaults are 24 hours and 7 days. */
public record MetricRetention(Duration raw, Duration rollup) {

    public MetricRetention {
        if (raw == null
                || rollup == null
                || raw.isZero()
                || raw.isNegative()
                || rollup.isZero()
                || rollup.isNegative()) {
            throw new IllegalArgumentException("metric retention windows must be positive");
        }
    }
}
