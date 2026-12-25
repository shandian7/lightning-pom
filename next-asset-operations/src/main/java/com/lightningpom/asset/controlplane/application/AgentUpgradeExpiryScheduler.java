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
package com.lightningpom.asset.controlplane.application;

import com.lightningpom.asset.core.usecase.ExpireStaleAgentUpgradesUseCase;
import com.lightningpom.core.security.PermissionContext;
import com.lightningpom.platform.controlplane.observation.ControlPlaneMetrics;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * The control plane's own answer to an upgrade that never finished.
 *
 * <p>Every instance runs the scan; the row's own status is the lock, so an attempt that is still applying
 * is claimed by exactly one instance and the other moves on. This is the counterpart to the agent's helper:
 * the helper rolls back on a local failure it can see, and this gives up on the attempt it cannot see -
 * without touching the machine, because the control plane cannot tell a broken version from a jittery
 * network.
 */
public final class AgentUpgradeExpiryScheduler {

    private final ExpireStaleAgentUpgradesUseCase expirer;
    private final Duration window;
    private final Clock clock;
    private final ControlPlaneMetrics metrics;

    public AgentUpgradeExpiryScheduler(
            ExpireStaleAgentUpgradesUseCase expirer, Duration window, Clock clock, ControlPlaneMetrics metrics) {
        this.expirer = expirer;
        this.window = window;
        this.clock = clock;
        this.metrics = metrics;
    }

    @Scheduled(fixedDelayString = "${lightningpom.agent.upgrade-expiry-scan-millis:30000}")
    public void scan() {
        PermissionContext.legacyEntry("scheduler.agentUpgradeExpiryScheduler.scan", this::scanBody);
    }

    private void scanBody() {
        tick(clock.instant());
    }

    /** One testable pass; one tenant's failure is metered and skipped, not carried to the next tenant. */
    public int tick(Instant now) {
        return expirer.expire(
                now,
                window,
                failure -> metrics.schedulerFailed(failure.getClass().getSimpleName()));
    }
}
