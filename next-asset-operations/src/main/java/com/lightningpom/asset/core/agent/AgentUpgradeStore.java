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
package com.lightningpom.asset.core.agent;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** The upgrade ledger: one row per attempt, updated as the agent reports phases. */
public interface AgentUpgradeStore {

    void create(AgentUpgradeRecord record);

    /**
     * Conditional on the expected status; returns false when another writer moved the row first.
     *
     * <p>The return value is the whole point of the method, and a caller that ignores it has no lock: the
     * update simply matched nothing, so the row stayed where it was while the caller carried on as if it
     * had moved.
     */
    boolean transition(
            TenantId tenant,
            String id,
            AgentUpgradeStatus expected,
            AgentUpgradeStatus next,
            String detail,
            String leaseOwner,
            Instant leaseExpiresAt,
            Instant now);

    /**
     * Takes the driving lease on a row. One row is one attempt, and an attempt drives an agent
     * through an offer, a package push and an apply - minutes of work with the agent in the middle.
     *
     * <p>Without a lease two control-plane instances (or one operator double-clicking) read the same
     * {@code PRECHECKED} row and both drive: each pushes the package and each sends the apply, and the
     * ledger keeps one row for two attempts. The condition is the lock - the update only succeeds while
     * the row is in the expected status and the lease is unheld, expired, or already this caller's.
     *
     * @return true when this caller now holds the lease
     */
    boolean claim(TenantId tenant, String id, AgentUpgradeStatus expected, String owner, Instant now, Instant until);

    /** Releases the lease on a row the caller holds, so a later attempt may take it. */
    void release(TenantId tenant, String id, String owner, Instant now);

    Optional<AgentUpgradeRecord> find(TenantId tenant, String id);

    List<AgentUpgradeRecord> listForAgent(TenantId tenant, AgentId agentId, int limit);

    List<AgentUpgradeRecord> listRecent(TenantId tenant, int limit);

    /**
     * The rows still applying, for the observer that gives up on an upgrade that never finished.
     * An upgrade whose agent never came back leaves the row applying forever, and the control plane has
     * to be the one that says so.
     */
    List<AgentUpgradeRecord> listApplying(TenantId tenant, Instant olderThan);
}
