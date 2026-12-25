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
package com.lightningpom.asset.core.usecase;

import com.lightningpom.asset.core.agent.AgentUpgradeRecord;
import com.lightningpom.asset.core.agent.AgentUpgradeStatus;
import com.lightningpom.asset.core.agent.AgentUpgradeStore;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.identity.TenantStore;
import java.time.Duration;
import java.time.Instant;
import java.util.function.Consumer;

/**
 * Gives up on the upgrades that never finished.
 *
 * <p>An upgrade that has been applied is not finished until the agent comes back on the new version. The
 * helper may have rolled back, the agent may have crashed on the way up, and the machine may simply never
 * have reached the new version - the runbook's permission prerequisites are the usual reason. Until
 * something says otherwise the row stays applying, and a row that stays applying forever reads as "in
 * progress" to an operator who needs to know the machine is stuck.
 *
 * <p>What this does is mark the attempt failed. It deliberately does <em>not</em> roll back: the control
 * plane cannot tell a version that is broken from a network that is jittering, and undoing a good install
 * because a heartbeat was late is worse than leaving a bad one for a human. The agent's own helper rolls
 * back on a local failure, where it can see the process.
 */
public final class ExpireStaleAgentUpgradesUseCase {

    private final AgentUpgradeStore upgrades;
    private final TenantStore tenants;

    public ExpireStaleAgentUpgradesUseCase(AgentUpgradeStore upgrades, TenantStore tenants) {
        this.upgrades = upgrades;
        this.tenants = tenants;
    }

    /**
     * Marks the attempts that have been applying for longer than the window.
     *
     * @param window how long an attempt may stay applying before the control plane gives up on it
     * @return how many rows were marked failed
     */
    public int expire(Instant now, Duration window) {
        return expire(now, window, failure -> {});
    }

    /** One tenant's failed sweep is reported and skipped rather than aborting every tenant after it. */
    public int expire(Instant now, Duration window, Consumer<RuntimeException> onFailure) {
        Instant overdue = now.minus(window);
        int expired = 0;
        for (TenantId tenant : FleetSweep.sweep(tenants).toList()) {
            try {
                for (AgentUpgradeRecord row : upgrades.listApplying(tenant, overdue)) {
                    boolean moved = upgrades.transition(
                            tenant,
                            row.id(),
                            AgentUpgradeStatus.APPLYING,
                            AgentUpgradeStatus.FAILED,
                            "the agent did not report the new version within the observation window",
                            null,
                            null,
                            now);
                    if (moved) {
                        expired++;
                    }
                }
            } catch (RuntimeException failure) {
                onFailure.accept(failure);
            }
        }
        return expired;
    }
}
