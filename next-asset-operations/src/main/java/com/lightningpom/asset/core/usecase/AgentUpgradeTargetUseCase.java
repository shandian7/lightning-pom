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

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentNotFoundException;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.port.AgentUpgradePackageSource;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.PlatformAdminStore;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import java.util.Optional;

/**
 * "What would this machine be upgraded to?" - the read that lets the console show 当前 → 目标 without the
 * operator typing a version (upgrade centre B).
 *
 * <p>The same permission shape as the precheck: the caller's own tenant answers first, a miss opens the
 * platform-admin gate before the tenant roster is swept, and the read carries the same {@code REVOKE_AGENT}
 * right the upgrade itself needs - a version is the platform's release plan, not something a read-only role
 * should be able to pull for any machine.
 */
public final class AgentUpgradeTargetUseCase {

    public static final Action ACTION = Action.REVOKE_AGENT;

    private final AgentStore agents;
    private final AgentUpgradePackageSource packages;
    private final TenantStore tenants;
    private final PlatformAdminStore platformAdmins;

    public AgentUpgradeTargetUseCase(
            AgentStore agents,
            AgentUpgradePackageSource packages,
            TenantStore tenants,
            PlatformAdminStore platformAdmins) {
        this.agents = agents;
        this.packages = packages;
        this.tenants = tenants;
        this.platformAdmins = platformAdmins;
    }

    public Target target(Principal caller, TenantId tenant, AgentId agentId) {
        AgentRecord agent = agents.findById(tenant, agentId).orElseGet(() -> {
            RoleBasedAuthorizer.requirePlatformAdmin(platformAdmins, caller);
            return resolveAcrossTenants(agentId);
        });
        TenantId agentTenant = agent.tenant();
        if (agentTenant.equals(tenant)) {
            RoleBasedAuthorizer.require(caller, ACTION, agentTenant);
            RoleBasedAuthorizer.requireRow(caller, ACTION, ResourceType.AGENT, agentTenant, agentId.value(), null);
        }
        return new Target(packages.version(), packages.packageName());
    }

    private AgentRecord resolveAcrossTenants(AgentId agentId) {
        return FleetSweep.sweep(tenants)
                .map(tenant -> agents.findById(tenant, agentId))
                .flatMap(Optional::stream)
                .findFirst()
                .orElseThrow(() -> new AgentNotFoundException("no such agent"));
    }

    public record Target(String version, String packageName) {}
}
