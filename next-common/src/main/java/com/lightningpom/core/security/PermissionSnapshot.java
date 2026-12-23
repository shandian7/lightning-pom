package com.lightningpom.core.security;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The effective permissions of one caller in one tenant, loaded once per request.
 *
 * <p>It is deliberately not stored in the Principal: a role change must be visible on the next request,
 * and putting this shape into Spring Session would also make the serialized session depend on the RBAC
 * model. A request-scoped holder re-reads it.
 */
public record PermissionSnapshot(
        Set<Action> actions,
        Set<String> menus,
        Set<String> buttons,
        Map<ResourceType, ResolvedScope> scopes,
        boolean platformAdmin,
        List<RoleRef> roles) {

    public PermissionSnapshot {
        actions = Set.copyOf(actions);
        menus = Set.copyOf(menus);
        buttons = Set.copyOf(buttons);
        scopes = Map.copyOf(scopes);
        roles = List.copyOf(roles);
    }

    public static PermissionSnapshot empty() {
        return new PermissionSnapshot(Set.of(), Set.of(), Set.of(), Map.of(), false, List.of());
    }

    public ResolvedScope scopeOf(ResourceType type) {
        return scopes.getOrDefault(type, ResolvedScope.empty());
    }

    public boolean allows(Action action) {
        return actions.contains(action);
    }
}
