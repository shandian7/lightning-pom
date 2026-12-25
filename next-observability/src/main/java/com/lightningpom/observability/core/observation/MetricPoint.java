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
package com.lightningpom.observability.core.observation;

import java.util.List;

/**
 * One point in a machine's metric history: a raw sample or a 5-minute bucket.
 *
 * <p>The timestamp is the sample instant or the bucket start. The metric list is ordered by
 * {@link AgentMetricKind}'s declaration order so two readers of the same window see the same shape. Raw points
 * carry one value per present metric with {@code sampleCount=1}; a metric the host could not report (memory or
 * disk with no total) is absent, never a fabricated zero.
 */
public record MetricPoint(long atEpochMillis, List<MetricValue> metrics) {

    public MetricPoint {
        if (atEpochMillis < 0) {
            throw new IllegalArgumentException("a metric point cannot be before the epoch");
        }
        metrics = List.copyOf(metrics);
    }

    /** One metric's aggregate inside a point. For raw samples all three are the same value. */
    public record MetricValue(AgentMetricKind metric, double avg, double max, double min, int sampleCount) {

        public MetricValue {
            if (metric == null) {
                throw new IllegalArgumentException("a metric value names its kind");
            }
            if (sampleCount < 1) {
                throw new IllegalArgumentException("a metric value has at least one sample");
            }
            if (max < min) {
                throw new IllegalArgumentException("a metric value's max cannot be below its min");
            }
        }
    }
}
