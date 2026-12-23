package com.lightningpom.core.security;

public class PlatformAdminUserNotFoundException extends IllegalStateException {
    public PlatformAdminUserNotFoundException(String message) {
        super(message);
    }
}
