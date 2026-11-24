package com.lightningpom.core.security;

/** The role moved between the read and this write; re-read and retry. */
public class RoleVersionConflictException extends IllegalStateException {
    public RoleVersionConflictException(String message) {
        super(message);
    }
}
