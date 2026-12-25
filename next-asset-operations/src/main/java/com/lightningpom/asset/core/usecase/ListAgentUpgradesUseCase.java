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
import com.lightningpom.asset.core.agent.AgentUpgradeStore;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.PlatformAdminStore;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import java.util.Comparator;
import java.util.List;

/** Reading the upgrade ledger: one machine's attempts, or the platform administrator's whole fleet. */
public final class ListAgentUpgradesUseCase {

    public static final Action ACTION = Action.READ_AGENTS;

    private final AgentUpgradeStore upgrades;
    private final TenantStore tenants;
    private final PlatformAdminStore platformAdmins;

    public ListAgentUpgradesUseCase(
            AgentUpgradeStore upgrades, TenantStore tenants, PlatformAdminStore platformAdmins) {
        this.upgrades = upgrades;
        this.tenants = tenants;
        this.platformAdmins = platformAdmins;
    }

    public List<AgentUpgradeRecord> forAgent(Principal caller, TenantId tenant, AgentId agentId, int limit) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        RoleBasedAuthorizer.requireRow(caller, ACTION, ResourceType.AGENT, tenant, agentId.value(), null);
        return upgrades.listForAgent(tenant, agentId, Math.max(1, Math.min(limit, 100)));
    }

    /**
     * The platform administrator's history across every tenant. Each per-tenant read is scoped and
     * the sweep is the tenant roster, not an unscoped statement: a caller refused by the gate learns nothing,
     * and the registry of unscoped reads does not grow for this view.
     */
    public List<AgentUpgradeRecord> fleet(Principal caller, int limit) {
        return fleet(caller, limit, null);
    }

    /**
     * The platform administrator's history across every tenant. Each per-tenant read is scoped and
     * the sweep is the tenant roster, not an unscoped statement: a caller refused by the gate learns nothing,
     * and the registry of unscoped reads does not grow for this view.
     *
     * <p>An {@code agentId} narrows the sweep to that machine's attempts wherever it lives, which is what
     * makes an attempt followable across tenants by the machine it was for.
     */
    public List<AgentUpgradeRecord> fleet(Principal caller, int limit, AgentId agentId) {
        RoleBasedAuthorizer.requirePlatformAdmin(platformAdmins, caller);
        int cap = Math.max(1, Math.min(limit, 100));
        return FleetSweep.sweep(tenants)
                .flatMap(tenant -> (agentId == null
                                ? upgrades.listRecent(tenant, cap)
                                : upgrades.listForAgent(tenant, agentId, cap))
                        .stream())
                .sorted(Comparator.comparing(AgentUpgradeRecord::createdAt).reversed())
                .limit(cap)
                .toList();
    }

    /** One page of the platform administrator's history. */
    public PageResult<AgentUpgradeRecord> fleetPage(Principal caller, AgentId agentId, PageRequest request) {
        List<AgentUpgradeRecord> all = fleet(caller, PageRequest.MAX_SIZE, agentId);
        int from = (int) Math.min(request.offset(), all.size());
        int to = (int) Math.min(from + request.size(), all.size());
        return PageResult.of(all.subList(from, to), all.size(), request);
    }
}
