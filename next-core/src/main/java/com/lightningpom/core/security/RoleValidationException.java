package com.lightningpom.core.security;

/** A role write that is refused with a stable machine-readable code. */
public class RoleValidationException extends IllegalArgumentException {

    private final String code;

    public RoleValidationException(String code, String message) {
        super(message);
        this.code = code;
    }

    public String code() {
        return code;
    }
}
