package com.lightningpom.core.security;

import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** The configured scope of one role for one resource type, before the multi-role union. */
public record ScopeSpec(ScopeKind kind, Set<UUID> ids) {

    public ScopeSpec {
        Objects.requireNonNull(kind, "kind");
        ids = Set.copyOf(ids);
        if (kind == ScopeKind.CUSTOM && ids.isEmpty()) {
            throw new RoleValidationException("CUSTOM_SCOPE_EMPTY", "a CUSTOM scope needs at least one resource id");
        }
        if (kind != ScopeKind.CUSTOM && !ids.isEmpty()) {
            throw new RoleValidationException("CUSTOM_SCOPE_IDS", "only a CUSTOM scope carries ids");
        }
    }

    public static ScopeSpec tenantWide() {
        return new ScopeSpec(ScopeKind.TENANT, Set.of());
    }

    public static ScopeSpec selfOnly() {
        return new ScopeSpec(ScopeKind.SELF, Set.of());
    }
}
