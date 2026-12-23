package com.lightningpom.observability.core.alert;

/** How loudly one rule speaks. The console sorts by it; it does not change routing in this release. */
public enum AlertSeverity {
    INFO,
    WARNING,
    CRITICAL
}
