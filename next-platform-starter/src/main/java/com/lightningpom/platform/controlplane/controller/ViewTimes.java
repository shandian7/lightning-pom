package com.lightningpom.platform.controlplane.controller;

import java.time.Instant;

/**
 * The one place a view turns an instant into the contract's epoch-millis number. Every time field on the wire
 * is epoch millis (the 2026-11-20 audit-remediation batch unified the three representations the console used to
 * carry); a nullable instant becomes a nullable number through here, so no view repeats the null guard.
 */
public final class ViewTimes {

    private ViewTimes() {}

    public static Long epochMilli(Instant instant) {
        return instant == null ? null : instant.toEpochMilli();
    }
}
