package com.lightningpom.core.security;

/** No role under this id in the caller's tenant. */
public class RoleNotFoundException extends IllegalStateException {
    public RoleNotFoundException(String message) {
        super(message);
    }
}
