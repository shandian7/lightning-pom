package com.lightningpom.core.security;

/** A write would leave the tenant without a full role or without a member holding one. */
public class LastFullRoleException extends IllegalStateException {
    public LastFullRoleException(String message) {
        super(message);
    }
}
