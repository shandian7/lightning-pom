package com.lightningpom.core.security;

/** A row exists but is outside the caller's data scope; the API answers it like an absence. */
public class RowScopeDeniedException extends IllegalStateException {
    public RowScopeDeniedException(String message) {
        super(message);
    }
}
