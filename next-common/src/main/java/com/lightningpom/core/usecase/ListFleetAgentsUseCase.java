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
package com.lightningpom.core.usecase;

import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.PlatformAdminStore;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import java.util.Comparator;
import java.util.List;

/**
 * The platform administrator's whole-fleet machine view: the names and versions the system
 * page's upgrade card picks from, across every tenant.
 *
 * <p>Each per-tenant read is scoped and the sweep is the tenant roster, not an unscoped statement, so
 * the registry of unscoped reads does not grow for this view. A row carries the same face a tenant's
 * own fleet list shows - id, name, version and last-seen, never a public key.
 */
public final class ListFleetAgentsUseCase {

    private final AgentStore agents;
    private final TenantStore tenants;
    private final PlatformAdminStore platformAdmins;

    public ListFleetAgentsUseCase(AgentStore agents, TenantStore tenants, PlatformAdminStore platformAdmins) {
        this.agents = agents;
        this.tenants = tenants;
        this.platformAdmins = platformAdmins;
    }

    /** A fleet can outgrow a page of upgrades, so the picker's ceiling is wider than the ledger's. */
    public List<AgentRecord> fleet(Principal caller, int limit) {
        RoleBasedAuthorizer.requirePlatformAdmin(platformAdmins, caller);
        int cap = Math.max(1, Math.min(limit, 500));
        return FleetSweep.sweep(tenants)
                .flatMap(tenant -> agents.list(tenant).stream())
                .sorted(Comparator.comparing(AgentRecord::name)
                        .thenComparing(a -> a.tenant().toString()))
                .limit(cap)
                .toList();
    }

    /**
     * One page of the fleet.
     *
     * <p>A picker that answered with the first few hundred machines and no way to ask for the rest is a
     * picker that cannot reach a machine - and the machines it cannot reach are the ones nobody upgraded.
     * The page is over the whole fleet, sorted by name, so a page is a stable window rather than a
     * different slice on every call.
     */
    public PageResult<AgentRecord> fleetPage(Principal caller, PageRequest request) {
        RoleBasedAuthorizer.requirePlatformAdmin(platformAdmins, caller);
        List<AgentRecord> all = FleetSweep.sweep(tenants)
                .flatMap(tenant -> agents.list(tenant).stream())
                .sorted(Comparator.comparing(AgentRecord::name)
                        .thenComparing(a -> a.tenant().toString()))
                .toList();
        int from = (int) Math.min(request.offset(), all.size());
        int to = (int) Math.min(from + request.size(), all.size());
        return PageResult.of(all.subList(from, to), all.size(), request);
    }
}
