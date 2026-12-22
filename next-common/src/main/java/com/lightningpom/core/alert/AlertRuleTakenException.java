package com.lightningpom.core.alert;

/** Another rule in this tenant already uses the name. */
public final class AlertRuleTakenException extends RuntimeException {

    public AlertRuleTakenException(String message) {
        super(message);
    }
}
