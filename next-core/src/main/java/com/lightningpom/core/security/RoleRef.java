package com.lightningpom.core.security;

import java.util.Objects;
import java.util.UUID;

/** One role as the permission payload names it, without exposing the full role definition. */
public record RoleRef(UUID id, String slug, String nameKey) {

    public RoleRef {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(slug, "slug");
        Objects.requireNonNull(nameKey, "nameKey");
    }
}
