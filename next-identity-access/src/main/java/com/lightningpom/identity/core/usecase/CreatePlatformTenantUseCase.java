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
package com.lightningpom.identity.core.usecase;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.PlatformAdminStore;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.identity.core.identity.AccountPolicy;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;

/**
 * A platform administrator opens a tenant and names its first owner. The platform administrator does not
 * become a member; the owner account is the tenant-side authority the new tenant starts with.
 */
public final class CreatePlatformTenantUseCase {

    private final TenantStore tenants;
    private final UserStore users;
    private final RbacBootstrap rbacBootstrap;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;
    private final PlatformAdminStore admins;

    public CreatePlatformTenantUseCase(
            TenantStore tenants,
            UserStore users,
            RbacBootstrap rbacBootstrap,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            PlatformAdminStore admins) {
        this.tenants = tenants;
        this.users = users;
        this.rbacBootstrap = rbacBootstrap;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
        this.admins = admins;
    }

    public TenantId create(Principal caller, String displayName, UUID ownerUserId, Instant now) {
        RoleBasedAuthorizer.requirePlatformAdmin(admins, caller);
        if (displayName == null || displayName.isBlank()) {
            throw new IllegalArgumentException("a tenant needs a display name");
        }
        if (displayName.length() > AccountPolicy.MAX_DISPLAY_NAME_CHARS) {
            throw new IllegalArgumentException(
                    "a tenant display name is at most " + AccountPolicy.MAX_DISPLAY_NAME_CHARS + " characters");
        }
        if (ownerUserId == null) {
            throw new IllegalArgumentException("the owner account is not known to this deployment");
        }
        var owner = users.findById(ownerUserId)
                .orElseThrow(() -> new IllegalArgumentException("the owner account is not known to this deployment"));
        if (!owner.isActive()) {
            throw new IllegalArgumentException("the owner account is not active");
        }
        TenantId tenant = new TenantId(UUID.randomUUID());
        unitOfWork.run(() -> {
            tenants.create(tenant, displayName.trim(), now);
            rbacBootstrap.initializeTenant(tenant, now);
            users.addMembership(ownerUserId, tenant, Set.of(Role.OWNER), now);
            audit.append(AuditEvent.of(
                    tenant,
                    caller.id(),
                    CreateTenantUseCase.ACTION,
                    AuditTargets.TENANT,
                    AuditDetails.of("name", displayName.trim(), "founder", ownerUserId.toString()),
                    now));
            return null;
        });
        return tenant;
    }
}
