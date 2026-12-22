package com.lightningpom.observability.core.observation;

import java.util.List;

/**
 * One point in a machine's metric history: a raw sample or a 5-minute bucket (M13a).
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
