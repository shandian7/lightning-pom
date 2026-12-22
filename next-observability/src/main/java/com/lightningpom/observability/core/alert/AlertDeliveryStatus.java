package com.lightningpom.observability.core.alert;

/** A delivery is pending, accepted, or dead after the bounded retries. */
public enum AlertDeliveryStatus {
    PENDING,
    SENT,
    DEAD
}
