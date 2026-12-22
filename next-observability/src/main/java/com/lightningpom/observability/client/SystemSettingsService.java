package com.lightningpom.observability.client;

import com.lightningpom.core.observation.MetricRetention;

/**
 * The deployment's own settings, as the observability service sees them.
 *
 * <p>The settings live in the system-config service. The metric history cleanup reads its two windows
 * through this port on every pass, so changing them does not need a restart.
 */
public interface SystemSettingsService {

    /** The two windows the metric history keeps: the raw samples and the rollup buckets. */
    MetricRetention retention();
}
