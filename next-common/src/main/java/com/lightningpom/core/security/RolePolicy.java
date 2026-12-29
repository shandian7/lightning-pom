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

import java.util.EnumMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Pure RBAC invariants: the subset rule and the definition of a full role. */
public final class RolePolicy {

    private RolePolicy() {}

    public static void requireSubset(
            PermissionSnapshot actor, Set<Action> actions, Map<ResourceType, ScopeSpec> scopes) {
        for (Action action : actions) {
            if (!actor.actions().contains(action)) {
                throw new RoleEscalationException("role grants " + action + " which the actor does not hold");
            }
        }
        for (Map.Entry<ResourceType, ScopeSpec> entry : scopes.entrySet()) {
            requireScopeSubset(entry.getKey(), actor.scopeOf(entry.getKey()), entry.getValue());
        }
    }

    private static void requireScopeSubset(ResourceType type, ResolvedScope allowed, ScopeSpec target) {
        if (allowed.none()) {
            throw new RoleEscalationException("role grants " + type + " rows the actor cannot see");
        }
        if (target.kind() == ScopeKind.TENANT && !allowed.tenantWide()) {
            throw new RoleEscalationException("role grants tenant-wide " + type + " rows");
        }
        requireScopeWithin(type, allowed, target);
    }

    private static void requireScopeWithin(ResourceType type, ResolvedScope allowed, ScopeSpec target) {
        if (target.kind() == ScopeKind.SELF && !(allowed.self() || allowed.tenantWide())) {
            throw new RoleEscalationException("role grants own " + type + " rows the actor cannot see");
        }
        if (target.kind() == ScopeKind.CUSTOM
                && !allowed.tenantWide()
                && !allowed.ids().containsAll(target.ids())) {
            throw new RoleEscalationException("role grants " + type + " ids the actor cannot see");
        }
    }

    public static boolean isFull(Set<Action> actions, Map<ResourceType, ScopeSpec> scopes) {
        Map<ResourceType, ScopeKind> kinds = new EnumMap<>(ResourceType.class);
        for (Map.Entry<ResourceType, ScopeSpec> entry : scopes.entrySet()) {
            kinds.put(entry.getKey(), entry.getValue().kind());
        }
        return isFullByKind(actions, kinds);
    }

    public static boolean isFullByKind(Set<Action> actions, Map<ResourceType, ScopeKind> scopes) {
        if (!actions.containsAll(Action.tenantOnly())) {
            return false;
        }
        for (ResourceType type : ResourceType.values()) {
            if (scopes.get(type) != ScopeKind.TENANT) {
                return false;
            }
        }
        return true;
    }

    /** The effective snapshot for a caller that has not gone through the request filter (tests, system entries). */
    public static PermissionSnapshot legacySnapshot(Principal caller) {
        return legacySnapshot(caller, false);
    }

    /** Legacy tenant grants plus the account's independent platform-administrator flag. */
    public static PermissionSnapshot legacySnapshot(Principal caller, boolean platformAdmin) {
        Set<Action> actions = new LinkedHashSet<>();
        for (Role role : caller.roles()) {
            actions.addAll(RoleBasedAuthorizer.grantsOf(role));
        }
        Map<ResourceType, ResolvedScope> scopes = new EnumMap<>(ResourceType.class);
        for (ResourceType type : ResourceType.values()) {
            scopes.put(type, ResolvedScope.all());
        }
        return new PermissionSnapshot(actions, Set.of(), Set.of(), scopes, platformAdmin, List.of());
    }

    /** A legacy role is a tenant-wide grant, so both its actions and every scope must be a subset. */
    public static void requireLegacyRolesSubset(Principal caller, Set<Role> roles) {
        PermissionSnapshot actor = RoleBasedAuthorizer.requireActor(caller);
        Set<Action> actions = new LinkedHashSet<>();
        for (Role role : roles) {
            actions.addAll(RoleBasedAuthorizer.grantsOf(role));
        }
        Map<ResourceType, ScopeSpec> scopes = new EnumMap<>(ResourceType.class);
        for (ResourceType type : ResourceType.values()) {
            scopes.put(type, ScopeSpec.tenantWide());
        }
        requireSubset(actor, actions, scopes);
    }

    public static void requireSubset(PermissionSnapshot actor, RoleDefinition role) {
        requireSubset(actor, role.actions(), role.scopes());
    }
}
