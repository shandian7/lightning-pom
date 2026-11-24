package com.lightningpom.core.security;

import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** One built-in role as RoleBootstrap writes it into a tenant. */
public record RoleSeed(
        UUID templateId,
        String slug,
        String nameKey,
        Set<Action> actions,
        Set<String> menus,
        Set<ResourceType> tenantScopedResources) {

    public RoleSeed {
        Objects.requireNonNull(templateId, "templateId");
        Objects.requireNonNull(slug, "slug");
        Objects.requireNonNull(nameKey, "nameKey");
        actions = Set.copyOf(actions);
        menus = Set.copyOf(menus);
        tenantScopedResources = Set.copyOf(tenantScopedResources);
    }
}
