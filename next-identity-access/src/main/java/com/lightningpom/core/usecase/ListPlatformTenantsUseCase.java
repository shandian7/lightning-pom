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

import com.lightningpom.core.identity.TenantRecord;
import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.PlatformAdminStore;
import com.lightningpom.core.security.Principal;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/** Platform metadata: the tenant registry, never a tenant's business rows. */
public final class ListPlatformTenantsUseCase {

    private final TenantStore tenants;
    private final PlatformAdminStore admins;

    public ListPlatformTenantsUseCase(TenantStore tenants, PlatformAdminStore admins) {
        this.tenants = tenants;
        this.admins = admins;
    }

    /**
     * The registry behind the platform screens. The fragment matches a tenant's display name or its id, so a
     * platform administrator can narrow a long list without knowing the uuid; the read itself stays
     * platform-only, which is what keeps this from being a cross-tenant enumeration door.
     */
    public List<TenantRecord> list(Principal caller, String query) {
        requirePlatformAdmin(caller, admins);
        String needle = query == null || query.isBlank() ? null : query.trim().toLowerCase(Locale.ROOT);
        return tenants.listAll().stream()
                .filter(tenant -> needle == null
                        || (tenant.displayName() != null
                                && tenant.displayName().toLowerCase(Locale.ROOT).contains(needle))
                        || tenant.id().toString().toLowerCase(Locale.ROOT).contains(needle))
                .toList();
    }

    static void requirePlatformAdmin(Principal caller, PlatformAdminStore admins) {
        if (!admins.exists(UUID.fromString(caller.id()))) {
            throw new AuthorizationException("principal " + caller.id() + " is not a platform administrator");
        }
    }
}
