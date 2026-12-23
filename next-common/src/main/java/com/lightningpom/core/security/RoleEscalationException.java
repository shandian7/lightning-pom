package com.lightningpom.core.security;

/** A role or assignment would grant more than the actor holds. */
public class RoleEscalationException extends IllegalArgumentException {
    public RoleEscalationException(String message) {
        super(message);
    }
}
