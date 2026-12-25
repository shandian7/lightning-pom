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

import com.lightningpom.core.TenantId;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Writes roles and member assignments under the tenant lock; every method runs in one transaction. */
public interface RoleWriteStore {

    RoleDefinition create(
            TenantId tenant,
            String slug,
            String nameKey,
            Set<Action> actions,
            Set<String> menus,
            Map<ResourceType, ScopeSpec> scopes,
            String actor,
            Instant now);

    RoleDefinition update(
            TenantId tenant,
            UUID roleId,
            long expectedVersion,
            String nameKey,
            Set<Action> actions,
            Set<String> menus,
            Map<ResourceType, ScopeSpec> scopes,
            String actor,
            Instant now);

    void delete(TenantId tenant, UUID roleId);

    /** Acquires the tenant write lock inside the caller's UnitOfWork before a guarded role assignment. */
    void lockTenant(TenantId tenant);

    void assignMember(TenantId tenant, UUID userId, List<UUID> roleIds, Instant now);

    /** Current members of one role, read before a change so their sessions can be evicted after it. */
    List<UUID> memberIds(TenantId tenant, UUID roleId);

    /**
     * Bumps the (tenant,user) permission-snapshot version after a role assignment changed what that person may
     * do. Called inside the same unit of work as the change; stores without the version column are silent.
     */
    default void bumpPermissionVersion(TenantId tenant, UUID userId) {
        // no storage for the version here
    }
}
