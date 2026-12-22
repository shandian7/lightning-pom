package com.lightningpom.core.security;

import com.lightningpom.core.TenantId;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** One tenant role with the action/menu/scope configuration an operator can read and revise. */
public record RoleDefinition(
        UUID id,
        TenantId tenant,
        String slug,
        String nameKey,
        boolean builtin,
        long version,
        Set<Action> actions,
        Set<String> menus,
        Map<ResourceType, ScopeSpec> scopes) {

    public RoleDefinition {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(slug, "slug");
        Objects.requireNonNull(nameKey, "nameKey");
        actions = Set.copyOf(actions);
        menus = Set.copyOf(menus);
        scopes = Map.copyOf(scopes);
    }
}
