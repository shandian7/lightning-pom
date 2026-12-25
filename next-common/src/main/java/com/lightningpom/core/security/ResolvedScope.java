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
package com.lightningpom.core.security;

import java.util.LinkedHashSet;
import java.util.Set;
import java.util.UUID;

/**
 * The effective row scope after unioning every role a caller holds. A role can contribute TENANT, SELF,
 * CUSTOM ids or any combination; the query builder turns this value into SQL once.
 */
public record ResolvedScope(boolean tenantWide, boolean self, Set<UUID> ids) {

    public ResolvedScope {
        ids = Set.copyOf(ids);
    }

    public static ResolvedScope empty() {
        return new ResolvedScope(false, false, Set.of());
    }

    public static ResolvedScope all() {
        return new ResolvedScope(true, false, Set.of());
    }

    public ResolvedScope withTenantWide() {
        return new ResolvedScope(true, self, ids);
    }

    public ResolvedScope withSelf() {
        return new ResolvedScope(tenantWide, true, ids);
    }

    public ResolvedScope withIds(Set<UUID> more) {
        Set<UUID> merged = new LinkedHashSet<>(ids);
        merged.addAll(more);
        return new ResolvedScope(tenantWide, self, merged);
    }

    public boolean none() {
        return !tenantWide && !self && ids.isEmpty();
    }

    /** Whether one row is inside this scope; the owner is the row's own column, never a request value. */
    public boolean allows(UUID id, String ownerId, String callerId) {
        if (tenantWide) {
            return true;
        }
        if (self && callerId != null && callerId.equals(ownerId)) {
            return true;
        }
        return ids.contains(id);
    }
}
