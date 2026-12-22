package com.lightningpom.observability.controlplane.controller;

import java.time.Instant;

/**
 * The one place a view turns an instant into the contract's epoch-millis number. Every time field on the wire
 * is epoch millis; a nullable instant becomes a nullable number through here, so no view repeats the null guard.
 */
final class ViewTimes {

    private ViewTimes() {}

    static Long epochMilli(Instant instant) {
        return instant == null ? null : instant.toEpochMilli();
    }
}
