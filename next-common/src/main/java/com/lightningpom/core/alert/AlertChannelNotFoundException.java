package com.lightningpom.core.alert;

/** The row is not this tenant's, or it does not exist; the two answers are deliberately one. */
public final class AlertChannelNotFoundException extends RuntimeException {

    public AlertChannelNotFoundException(String message) {
        super(message);
    }
}
