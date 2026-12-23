package com.lightningpom.asset.core.service;

/** The row is not this tenant's, or it does not exist; the two answers are deliberately one. */
public final class ServiceNotFoundException extends RuntimeException {

    public ServiceNotFoundException(String message) {
        super(message);
    }
}
