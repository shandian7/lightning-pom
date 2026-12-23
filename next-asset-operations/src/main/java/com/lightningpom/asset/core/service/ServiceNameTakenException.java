package com.lightningpom.asset.core.service;

/** Another service on the same agent already uses the name. */
public final class ServiceNameTakenException extends RuntimeException {

    public ServiceNameTakenException(String message) {
        super(message);
    }
}
