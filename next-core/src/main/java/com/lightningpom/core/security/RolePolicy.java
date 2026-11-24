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
            ResolvedScope allowed = actor.scopeOf(entry.getKey());
            if (allowed.none()) {
                throw new RoleEscalationException("role grants " + entry.getKey() + " rows the actor cannot see");
            }
            ScopeSpec target = entry.getValue();
            if (target.kind() == ScopeKind.TENANT && !allowed.tenantWide()) {
                throw new RoleEscalationException("role grants tenant-wide " + entry.getKey() + " rows");
            }
            if (target.kind() == ScopeKind.SELF && !(allowed.self() || allowed.tenantWide())) {
                throw new RoleEscalationException("role grants own " + entry.getKey() + " rows the actor cannot see");
            }
            if (target.kind() == ScopeKind.CUSTOM
                    && !allowed.tenantWide()
                    && !allowed.ids().containsAll(target.ids())) {
                throw new RoleEscalationException("role grants " + entry.getKey() + " ids the actor cannot see");
            }
        }
    }

    public static boolean isFull(Set<Action> actions, Map<ResourceType, ScopeSpec> scopes) {
        if (!actions.containsAll(Action.tenantOnly())) {
            return false;
        }
        for (ResourceType type : ResourceType.values()) {
            ScopeSpec scope = scopes.get(type);
            if (scope == null || scope.kind() != ScopeKind.TENANT) {
                return false;
            }
        }
        return true;
    }

    /** The effective snapshot for a caller that has not gone through the request filter (tests, system entries). */
    public static PermissionSnapshot legacySnapshot(Principal caller) {
        Set<Action> actions = new LinkedHashSet<>();
        for (Role role : caller.roles()) {
            actions.addAll(RoleBasedAuthorizer.grantsOf(role));
        }
        Map<ResourceType, ResolvedScope> scopes = new EnumMap<>(ResourceType.class);
        for (ResourceType type : ResourceType.values()) {
            scopes.put(type, ResolvedScope.all());
        }
        return new PermissionSnapshot(actions, Set.of(), Set.of(), scopes, false, List.of());
    }
}
