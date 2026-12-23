package com.lightningpom.core.alert;

/** The delivery is not this tenant's, or it does not exist. */
public final class AlertDeliveryNotFoundException extends RuntimeException {

    public AlertDeliveryNotFoundException(String message) {
        super(message);
    }
}
