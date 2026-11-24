package com.lightningpom.core.alert;

/** Another channel in this tenant already uses the name. */
public final class AlertChannelTakenException extends RuntimeException {

    public AlertChannelTakenException(String message) {
        super(message);
    }
}
