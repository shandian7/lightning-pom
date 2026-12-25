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
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.MenuCatalog;
import com.lightningpom.core.security.RbacBootstrapStore;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.core.security.RoleSeed;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Copies the platform's three built-in roles into every tenant and backfills member assignments from the
 * legacy app_membership table. Idempotent: the store skips rows that already exist, so a restart repairs a
 * partial first boot without duplicating anything.
 */
public final class RbacBootstrap {

    public static final UUID OWNER_TEMPLATE = UUID.fromString("00000000-0000-0000-0000-000000000001");
    public static final UUID OPERATOR_TEMPLATE = UUID.fromString("00000000-0000-0000-0000-000000000002");
    public static final UUID OBSERVER_TEMPLATE = UUID.fromString("00000000-0000-0000-0000-000000000003");

    private final RbacBootstrapStore store;

    public RbacBootstrap(RbacBootstrapStore store) {
        this.store = store;
    }

    public void run(Instant now) {
        for (TenantId tenant : store.tenantIds()) {
            initializeTenant(tenant, now);
        }
    }

    public void initializeTenant(TenantId tenant, Instant now) {
        store.initializeTenant(tenant, seeds(), now);
    }

    private static List<RoleSeed> seeds() {
        Set<ResourceType> allScopes = EnumSet.allOf(ResourceType.class);
        List<RoleSeed> out = new ArrayList<>(3);
        out.add(seed(Role.OWNER, OWNER_TEMPLATE, "owner", "role.owner", allScopes));
        out.add(seed(Role.OPERATOR, OPERATOR_TEMPLATE, "operator", "role.operator", allScopes));
        out.add(seed(Role.OBSERVER, OBSERVER_TEMPLATE, "observer", "role.observer", allScopes));
        return List.copyOf(out);
    }

    private static RoleSeed seed(
            Role role, UUID templateId, String slug, String nameKey, Set<ResourceType> tenantScopes) {
        Set<Action> actions = RoleBasedAuthorizer.grantsOf(role);
        return new RoleSeed(templateId, slug, nameKey, actions, MenuCatalog.menusFor(actions), tenantScopes);
    }
}
