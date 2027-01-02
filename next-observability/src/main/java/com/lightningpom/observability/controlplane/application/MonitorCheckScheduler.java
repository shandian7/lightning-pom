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

import com.lightningpom.core.security.PermissionContext;
import com.lightningpom.observability.core.monitor.MonitorStore;
import com.lightningpom.observability.core.usecase.RunMonitorChecksUseCase;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Runs due monitor checks on a fixed delay and prunes check history past its retention window. Every pass
 * scans every tenant: the per-run claim on the item row is what makes concurrent instances safe, not a
 * tenant lease.
 */
public final class MonitorCheckScheduler {

    private static final Duration PRUNE_EVERY = Duration.ofHours(1);

    private final RunMonitorChecksUseCase runner;
    private final MonitorStore store;
    private final Clock clock;
    private final int retentionDays;

    private volatile Instant lastPrune;

    public MonitorCheckScheduler(RunMonitorChecksUseCase runner, MonitorStore store, Clock clock, int retentionDays) {
        this.runner = runner;
        this.store = store;
        this.clock = clock;
        this.retentionDays = retentionDays;
    }

    @Scheduled(fixedDelayString = "${lightningpom.monitor.scan-millis:15000}")
    public void scan() {
        PermissionContext.legacyEntry("scheduler.monitorCheckScheduler.scan", () -> tick(clock.instant()));
    }

    /** One testable pass: due checks, then a bounded history prune when its window allows. */
    public int tick(Instant now) {
        int ran = runner.runDue(now);
        pruneIfDue(now);
        return ran;
    }

    private void pruneIfDue(Instant now) {
        if (retentionDays < 1) {
            return;
        }
        Instant previous = lastPrune;
        if (previous != null && now.isBefore(previous.plus(PRUNE_EVERY))) {
            return;
        }
        lastPrune = now;
        store.pruneChecks(now.minus(Duration.ofDays(retentionDays)).toEpochMilli());
    }
}
