package com.lightningpom.core.service;

/** The agent refused a service frame (a stale or reused definition version, or an action with no definition). */
public final class ServiceRejectedException extends RuntimeException {

    public ServiceRejectedException(String message) {
        super(message);
    }
}
