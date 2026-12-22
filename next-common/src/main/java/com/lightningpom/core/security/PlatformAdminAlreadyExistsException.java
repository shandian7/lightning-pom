package com.lightningpom.core.security;

public class PlatformAdminAlreadyExistsException extends IllegalStateException {
    public PlatformAdminAlreadyExistsException(String message) {
        super(message);
    }
}
