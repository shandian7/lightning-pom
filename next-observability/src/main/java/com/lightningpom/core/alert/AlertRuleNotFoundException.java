package com.lightningpom.core.alert;

/** The rule is not this tenant's, or it does not exist. */
public final class AlertRuleNotFoundException extends RuntimeException {

    public AlertRuleNotFoundException(String message) {
        super(message);
    }
}
