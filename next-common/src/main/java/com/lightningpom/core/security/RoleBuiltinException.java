package com.lightningpom.core.security;

/** The built-in baseline roles may be edited but never deleted. */
public class RoleBuiltinException extends IllegalStateException {
    public RoleBuiltinException(String message) {
        super(message);
    }
}
