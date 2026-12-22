package com.lightningpom.core.observation;

import java.time.Duration;

/** The two retention windows the daily cleanup reads (M13a). Defaults are 24 hours and 7 days. */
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
