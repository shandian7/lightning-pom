package com.lightningpom.core.identity;

/** Raised when another tenant already uses the requested display name. */
public class TenantDisplayNameTakenException extends RuntimeException {
    public TenantDisplayNameTakenException(String displayName) {
        super("a tenant named " + displayName + " already exists");
    }
}
