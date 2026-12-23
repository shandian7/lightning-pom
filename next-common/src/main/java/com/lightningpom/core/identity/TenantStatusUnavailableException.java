package com.lightningpom.core.identity;

/** Raised when a tenant status cannot be read because its backing store is unavailable. */
public class TenantStatusUnavailableException extends RuntimeException {

    public TenantStatusUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
