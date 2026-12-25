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
package com.lightningpom.observability.controlplane.application;

import com.lightningpom.core.observation.MetricRetention;
import com.lightningpom.core.security.PermissionContext;
import com.lightningpom.observability.core.port.MetricHistoryStore;
import com.lightningpom.platform.controlplane.observation.ControlPlaneMetrics;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * The daily cleanup of the metric history.
 *
 * <p>Every control-plane instance runs the scan; the one-row lease makes only one of them do the work. The
 * claim also requires the last completed cleanup to be at least a day old, so a ten-minute scan still means
 * one cleanup per day per deployment rather than one per tick.
 *
 * <p>A failed delete is not marked finished: the lease runs out after ten minutes and the next scan retries,
 * while the raw and rollup windows stay the deployment's configured values. The lease table carries no
 * history rows itself; see V90.
 */
public final class MetricHistoryCleanupScheduler {

    private static final System.Logger LOG = System.getLogger(MetricHistoryCleanupScheduler.class.getName());

    static final Duration LEASE = Duration.ofMinutes(10);
    private static final Duration DAILY = Duration.ofHours(24);

    private final MetricHistoryStore history;
    private final Supplier<MetricRetention> retention;
    private final String owner = UUID.randomUUID().toString();
    private final Clock clock;
    private final ControlPlaneMetrics metrics;

    public MetricHistoryCleanupScheduler(MetricHistoryStore history, Supplier<MetricRetention> retention, Clock clock) {
        this(history, retention, clock, ControlPlaneMetrics.unrecorded());
    }

    /** The wired shape: the pass that throws is counted on the deployment's shared meters. */
    public MetricHistoryCleanupScheduler(
            MetricHistoryStore history, Supplier<MetricRetention> retention, Clock clock, ControlPlaneMetrics metrics) {
        this.history = history;
        this.retention = retention;
        this.clock = clock;
        this.metrics = metrics;
    }

    /** Fixed windows for tests; the running bean reads the platform settings through the supplier. */
    public MetricHistoryCleanupScheduler(
            MetricHistoryStore history, Duration rawRetention, Duration rollupRetention, Clock clock) {
        this(history, () -> new MetricRetention(rawRetention, rollupRetention), clock);
    }

    @Scheduled(
            fixedDelayString = "${lightningpom.metrics.cleanup-scan-millis:600000}",
            initialDelayString = "${lightningpom.metrics.cleanup-initial-delay-millis:60000}")
    public void scan() {
        PermissionContext.legacyEntry("scheduler.metricHistoryCleanupScheduler.scan", this::scanBody);
    }

    private void scanBody() {
        tick(clock.instant());
    }

    /** One testable pass: claim the day's cleanup, delete both windows, then stamp and release the lease. */
    public void tick(Instant now) {
        if (!history.claimCleanup(owner, now, now.plus(LEASE), now.minus(DAILY))) {
            return;
        }
        try {
            MetricRetention windows = retention.get();
            int raw = history.deleteRawBefore(now.minus(windows.raw()));
            int rollup = history.deleteRollupBefore(now.minus(windows.rollup()));
            if (!history.finishCleanup(owner, now)) {
                LOG.log(
                        System.Logger.Level.WARNING,
                        "metric cleanup lease was taken over before finish; another instance owns the next pass");
                return;
            }
            LOG.log(
                    System.Logger.Level.INFO,
                    "metric cleanup removed " + raw + " raw samples and " + rollup + " rollup buckets");
        } catch (RuntimeException failed) {
            // The lease stays until it expires: the next owner retries both deletes, which are themselves
            // idempotent. Marking the day finished here would lose the work.
            metrics.schedulerFailed(failed.getClass().getSimpleName());
            LOG.log(System.Logger.Level.WARNING, "metric cleanup failed; the lease will expire and retry", failed);
        }
    }
}
