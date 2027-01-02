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
package com.lightningpom.audit.controlplane.application;

import com.lightningpom.audit.core.geo.IpGeoDatasetFetcher;
import com.lightningpom.audit.core.geo.IpGeoService;
import com.lightningpom.core.security.PermissionContext;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Refreshes the geo dataset from the configured update URL on its interval. Off unless
 * {@code lightningpom.ip-geo.auto-update.enabled} names a URL: an installation whose operator uploads the
 * dataset by hand must not generate outbound traffic on its own.
 */
public final class IpGeoAutoUpdateScheduler {

    private static final System.Logger LOG = System.getLogger(IpGeoAutoUpdateScheduler.class.getName());

    private final IpGeoService geo;
    private final IpGeoDatasetFetcher fetcher;
    private final Clock clock;
    private final Duration interval;

    private volatile Instant lastAttempt;

    public IpGeoAutoUpdateScheduler(IpGeoService geo, IpGeoDatasetFetcher fetcher, Clock clock, Duration interval) {
        this.geo = geo;
        this.fetcher = fetcher;
        this.clock = clock;
        this.interval = interval;
    }

    @Scheduled(fixedDelayString = "${lightningpom.ip-geo.auto-update.scan-millis:60000}")
    public void scan() {
        PermissionContext.legacyEntry("scheduler.ipGeoAutoUpdateScheduler.scan", this::scanBody);
    }

    private void scanBody() {
        tick(clock.instant());
    }

    /** One testable pass; returns true when a refresh was attempted. Never throws. */
    public boolean tick(Instant now) {
        if (!geo.remoteConfigured()) {
            return false;
        }
        Instant previous = lastAttempt;
        if (previous != null && now.isBefore(previous.plus(interval))) {
            return false;
        }
        lastAttempt = now;
        try {
            String content = geo.fetchRemote(fetcher);
            geo.importRemote(content, now);
            return true;
        } catch (RuntimeException failed) {
            // A failed refresh leaves the previous dataset in place; the next interval tries again.
            LOG.log(System.Logger.Level.WARNING, "ip geo auto update failed: " + failed.getMessage());
            return false;
        }
    }
}
