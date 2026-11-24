package com.lightningpom.core.security;

/** The tenant already has a role with this slug. */
public class RoleSlugTakenException extends IllegalStateException {
    public RoleSlugTakenException(String message) {
        super(message);
    }
}
